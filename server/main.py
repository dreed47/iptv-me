"""IPTV Me server: the TV app's settings, and the page that edits them."""

import json
import logging
import os
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Path, Query, Request
from fastapi.responses import FileResponse, RedirectResponse, Response
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field, field_validator, model_validator

import nearby
import tuning
from adding import Adding, fetch_channels, fetch_current, fetch_kept_guide, wanted
from because import Because
from button import Button, ask_manager
from cast import Cast, blank, filled, grouped
from finding import Finder, Newest, Replaced, fetch_found
from games import REGIONAL_SPORTS, Games, fetch_schedule, fetch_search, station_network
from guide import AddedGuide, Guide
from inside import reach, use
from movies import DETAILS_PAUSE_SECONDS, FINISHED_PART, STARTED_SECONDS, WATCH_SECONDS, Movies, pick_title, fetch_movie, fetch_movies
from playing import Playing
from remote import Full, Remote
from series import Series, fetch_series, fetch_series_list
from store import ANTENNA, CHARACTERS, FEED, LANGUAGES, NO_NETWORK, PRESETS, SERVICES, SPORTS, Store, character_address, check_address
from streaming import CREDIT, KidsStreaming, Streaming, check_key, fetch_tmdb, find_titles, with_library
from updates import MANAGER, RELEASES, Updates, numbers
from watching import Player, SmallReplies, routes

logger = logging.getLogger("uvicorn.error")
HERE = os.path.dirname(os.path.abspath(__file__))
APK = "iptv-me.apk"
LINEUP_FRESH_SECONDS = 60
EPISODES_WAIT_SECONDS = 3       # for TMDB's words about episodes, before a series opens without them
LINEUP_MAX_BYTES = 5_000_000
PICTURES_FRESH_SECONDS = 24 * 3600
PICTURES_RETRY_SECONDS = 600
GUIDE_MAX_BYTES = 40_000_000
MANAGER_GUIDE_FRESH_SECONDS = 1800
ANTENNA_GUIDE_FRESH_SECONDS = 6 * 3600
GUIDE_HOURS = 24
PHOTO_MAX_BYTES = 500_000         # the page makes a photo much smaller than this before it sends it
PIN_TRIES = 5
PIN_WAIT_SECONDS = 60
NOT_FOR_KIDS = re.compile(r"XXX|ADULT", re.IGNORECASE)      # never offered in the search for kids' channels


def clean_name(raw):
    """"US: MOTORTREND HD" becomes "MOTORTREND HD". Keep in step with cleanName in Server.kt."""
    name = re.sub(r"^(24/7|[A-Z&]{2,5}): *(: *)?", "", raw)
    return re.sub("[\u1d2c-\u1d6a]+", "", name).strip() or raw


def country_tag(raw):
    """The "US" of "US: MOTORTREND HD", or nothing."""
    tag = re.match(r"([A-Z]{2}): ", raw)
    return tag[1] if tag else ""


def get_lineup(base):
    with urllib.request.urlopen(reach(f"{base}/lineup.json"), timeout=8) as response:
        return json.loads(response.read(LINEUP_MAX_BYTES))


def fetch_lineup(base):
    return parse_lineup(get_lineup(base))


def parse_lineup(rows):
    """ImageURL already has the pictures chosen on IPTV Manager's Logos page."""
    return [
        {"number": str(r["GuideNumber"]), "name": clean_name(r["GuideName"]), "image": web_address(r.get("ImageURL")),
         "tag": country_tag(r["GuideName"])}
        for r in rows
    ]


def web_address(value):
    return value if isinstance(value, str) and re.match(r"https?://", value) else None


def same_name(name):
    """"ANTENNA TV" and "Antenna", or "GRIT HD" and "GRIT", are the same channel."""
    return re.sub(r"[^A-Z0-9]|\b(HD|TV)\b", "", name.upper())


def fetch_antenna(base):
    return parse_antenna(get_lineup(base))


def parse_antenna(rows):
    """An HDHomeRun's channels, without the ATSC 3.0 ones: those are locked or have sound a TV app can't decode."""
    return [
        {"number": str(r["GuideNumber"]), "name": r["GuideName"], "url": r["URL"]}
        for r in rows
        if not r.get("DRM") and r.get("AudioCodec") != "AC4" and r["URL"].startswith("http://")
    ]


def ask_hdhomerun(base, what, timeout, limit):
    """HDHomeRun's online guide. The key changes often, so read it each time and never save or log it."""
    with urllib.request.urlopen(f"{base}/discover.json", timeout=4) as response:
        key = json.loads(response.read(100_000))["DeviceAuth"]
    query = urllib.parse.urlencode({"DeviceAuth": key})
    with urllib.request.urlopen(f"https://api.hdhomerun.com/api/{what}?{query}", timeout=timeout) as response:
        return response.read(limit)


def fetch_pictures(base):
    return parse_pictures(json.loads(ask_hdhomerun(base, "guide", 6, LINEUP_MAX_BYTES)))


def fetch_antenna_guide(base):
    return ask_hdhomerun(base, "xmltv", 60, GUIDE_MAX_BYTES)


def fetch_manager_guide(base):
    with urllib.request.urlopen(reach(f"{base}/epg.xml"), timeout=30) as response:
        return response.read(GUIDE_MAX_BYTES)


def parse_pictures(rows):
    return {str(r["GuideNumber"]): r["ImageURL"] for r in rows if web_address(r.get("ImageURL"))}


class Pictures:
    """Antenna channel pictures by channel number, asked for once a day. The last good list survives an outage."""

    def __init__(self, store, fetch):
        self.store, self.fetch = store, fetch
        self.lock = threading.Lock()
        self.base, self.next = None, 0

    def get(self, base):
        with self.lock:
            if base and (base != self.base or time.monotonic() >= self.next):
                self.base, wait = base, PICTURES_RETRY_SECONDS
                try:
                    self.store.cache_put("pictures", self.fetch(base))
                    wait = PICTURES_FRESH_SECONDS
                except Exception as exc:
                    logger.warning("Antenna pictures failed: %s", type(exc).__name__)   # the full error can hold the key
                self.next = time.monotonic() + wait
            return self.store.cache_get("pictures") or {}


class Source:
    """One place channels come from: its saved address and the last channel list it gave."""

    def __init__(self, store, kind, label, fetch, first_address=""):
        self.store, self.kind, self.label, self.fetch = store, kind, label, fetch
        self.cache = "lineup" if kind == "manager" else kind
        self.lock = threading.Lock()
        self.at, self.ok = None, False
        try:
            self.first = check_address(first_address) if first_address else ""
        except ValueError as exc:
            logger.warning("First address for %s ignored: %s", label, exc)
            self.first = ""

    def address(self):
        return self.store.address(self.kind) or self.first

    def channels(self):
        """The channels, or the last list seen if the source is not answering. Also says which."""
        with self.lock:
            if self.at is None or time.monotonic() - self.at > LINEUP_FRESH_SECONDS:
                self.at, self.ok = time.monotonic(), False
                if self.address():
                    try:
                        self.store.cache_put(self.cache, self.read(self.address()))
                        self.ok = True
                    except ValueError as exc:
                        logger.warning("Channel list from %s failed: %s", self.label, exc)
            return self.store.cache_get(self.cache) or [], self.ok

    def read(self, base):
        """The channel list at an address, or a ValueError the page can show."""
        wrong = f"Something answered, but it isn\u2019t {self.label}"
        try:
            rows = self.fetch(base)
        except urllib.error.HTTPError:
            raise ValueError(wrong)
        except OSError:
            raise ValueError("Nothing answered at that address")
        except Exception:
            raise ValueError(wrong)
        if not rows and self.kind != "manager":     # with no list in IPTV Manager, people can still search and add
            raise ValueError("It answered, but its channel list is empty")
        return rows

    def save(self, address, rows):
        with self.lock:
            self.store.save_address(self.kind, address)
            self.store.cache_put(self.cache, rows)
            self.at, self.ok = time.monotonic(), bool(address)


class Settings(BaseModel):
    changes: dict


class ChannelChange(BaseModel):
    shown: bool | None = None
    preset: str | None = None
    network: str | None = None
    favorite: bool | None = None


class FavoriteOrder(BaseModel):
    channels: list[Annotated[str, Field(max_length=20)]] = Field(max_length=5000)


class Reset(BaseModel):
    confirm: bool


class Address(BaseModel):
    address: str = Field(max_length=300)
    inside: str = Field("", max_length=300)     # sent by IPTV Manager when both apps run on one computer


class Key(BaseModel):
    key: str = Field(max_length=500)


class Session(BaseModel):
    id: str = Field(min_length=8, max_length=64)
    number: str = Field(min_length=1, max_length=20)
    name: str = Field(max_length=200)
    preset: str
    feed: int = Field(default=0, ge=0, le=9)                # 0 is the channel's own. Apps before 0.56 don't say.
    watched: float = Field(ge=0, le=7 * 86400)
    stops: int = Field(ge=0, le=100_000)
    stopped: float = Field(ge=0, le=7 * 86400)


class TvVersion(BaseModel):
    tv: str = Field(min_length=1, max_length=60)            # the name the TV gives itself
    version: str = Field(max_length=30)

    @field_validator("version")
    @classmethod
    def plain(cls, version):
        if not numbers(version):
            raise ValueError("send a version like 0.59")
        return version.strip()


class TvName(BaseModel):
    name: str = Field(max_length=40)                        # empty for the TV's own name


class Tap(BaseModel):
    """One button of the remote, or words to search for."""
    key: Literal["up", "down", "left", "right", "ok", "back", "play", "louder", "quieter"] | None = None
    search: str | None = Field(default=None, max_length=100)

    @field_validator("search")
    @classmethod
    def one_line(cls, text):
        return text and " ".join(text.split())

    @model_validator(mode="after")
    def one_of_them(self):
        if bool(self.key) == bool(self.search):
            raise ValueError("send a key or words to search for")
        return self


class OnTv(BaseModel):
    tv: str = Field(max_length=60)                          # the name of the TV
    kind: Literal["live", "movie", "series", "game"]
    id: str = Field(default="", max_length=20)              # the channel's key, or the title's number
    title: str = Field(max_length=300)
    detail: str = Field(default="", max_length=300)
    season: int | None = Field(default=None, ge=0, le=9999)
    episode: int | None = Field(default=None, ge=0, le=99999)
    pauses: bool = False                                    # live TV that can pause. Older TV apps can't and don't say


class Place(BaseModel):
    position: float = Field(ge=0, le=7 * 86400)
    length: float = Field(gt=0, le=7 * 86400)


class Person(BaseModel):
    name: str = Field(max_length=100)
    kids: bool = False


class Character(BaseModel):
    character: str | None


class TextSize(BaseModel):
    text: str = Field(max_length=20)


class Press(BaseModel):
    anyway: bool = False            # somebody watches, and that is fine


class NewName(BaseModel):
    name: str = Field(max_length=100)


class Pin(BaseModel):
    pin: str = Field(max_length=20)


class KidsChoice(BaseModel):
    allowed: bool
    name: str = Field(default="", max_length=200)


class Watched(BaseModel):
    watched: bool


class PinCheck:
    """Says whether a PIN is right. After a few wrong ones in a row, nobody can try for a minute."""

    def __init__(self, store):
        self.store, self.lock = store, threading.Lock()
        self.wrong, self.until = 0, 0

    def fits(self, pin):
        with self.lock:
            if time.monotonic() < self.until:
                raise HTTPException(429, "Too many wrong PINs. Wait a minute")
            if self.store.pin_fits(pin):
                self.wrong = 0
                return True
            self.wrong += 1
            if self.wrong >= PIN_TRIES:
                self.wrong, self.until = 0, time.monotonic() + PIN_WAIT_SECONDS
            return False


def known_shape(number, digits, what):
    if not (number.isascii() and number.isdigit() and len(number) <= digits):
        raise HTTPException(404, f"No such {what}")


def create_app(data_dir, manager_url, fetch=fetch_lineup, antenna=fetch_antenna, schedule=fetch_schedule, search=fetch_search,
               pictures=fetch_pictures, manager_guide=fetch_manager_guide, antenna_guide=fetch_antenna_guide,
               movies=fetch_movies, movie=fetch_movie, movie_pause=DETAILS_PAUSE_SECONDS,
               series_list=fetch_series_list, series=fetch_series, watch=0,
               tmdb_key="", tmdb=fetch_tmdb, find=find_titles, pick=pick_title,
               found=fetch_found, find_channels=fetch_channels, current_channels=fetch_current, added_guide=fetch_kept_guide,
               updates=None, manager_updates=None, player=None, button=None, ask=ask_manager):
    player = player or Player()

    @asynccontextmanager
    async def lifespan(_):
        yield
        await player.close()                    # stop ffmpeg and remove its files

    app = FastAPI(title="IPTV Me", docs_url=None, redoc_url=None, lifespan=lifespan)
    app.add_middleware(SmallReplies, minimum_size=10_000)     # a day of listings is large, and mostly repeats
    store = Store(os.path.join(data_dir, "iptv-me.db"))
    use(*store.inside())
    games = Games(store, schedule, search)
    pictures = Pictures(store, pictures)
    key_from_env = bool(tmdb_key)
    tmdb_key = tmdb_key or store.tmdb_key()
    streaming = Streaming(store, tmdb_key, tmdb, find)
    kids_rows = KidsStreaming(store, tmdb_key, tmdb, find)
    finder = Finder(store, found)
    newest = Newest()
    adding = Adding(store, same_name, find_channels, current_channels)
    cast = Cast(store, tmdb_key, tmdb, find)
    asking = ThreadPoolExecutor(4, "episodes")
    pin_check = PinCheck(store)
    playing = Playing()
    remote = Remote()
    updates = updates or Updates(on=False)      # only the real app looks for releases
    manager_updates = manager_updates or Updates(on=False, app=MANAGER)
    updates.follow(store.settings()["beta"])
    manager_updates.follow(updates.beta)
    button = button or Button()

    def not_picked(kind):
        return lambda number: streaming.title(kind, number) or kids_rows.title(kind, number) or finder.title(kind, number)

    library = Movies(store, movies, movie, movie_pause, not_picked("movie"))
    shows = Series(store, series_list, series, movie_pause, not_picked("series"))

    def one_title(base, kind, number, person):
        return (library if kind == "movie" else shows).one(base, number, person)

    because = Because(store, cast, one_title)
    guides = {
        "manager": Guide(store, "manager", manager_guide, MANAGER_GUIDE_FRESH_SECONDS),
        "antenna": Guide(store, "antenna", antenna_guide, ANTENNA_GUIDE_FRESH_SECONDS),
    }
    added_listings = AddedGuide(store, added_guide, wanted, MANAGER_GUIDE_FRESH_SECONDS)
    sources = {
        "manager": Source(store, "manager", "IPTV Manager", fetch, manager_url),
        "antenna": Source(store, "antenna", "an HDHomeRun", antenna),
    }

    wake = threading.Event()

    def look_for_changes():
        """Keep movies and series up to date while no TV is asking for them."""
        while True:
            try:
                adding.refresh(sources["manager"].address())
                added_listings.shows(sources["manager"].address())
            except Exception as exc:
                logger.warning("The check of the added channels failed: %s", type(exc).__name__)
            for kind in (library, shows):
                try:
                    kind.picked(sources["manager"].address())
                except Exception as exc:
                    logger.warning("The check for new %s failed: %s", kind.kind, type(exc).__name__)
            for rows in (streaming, kids_rows):
                try:
                    rows.refresh(sources["manager"].address(), library.refreshed)
                except Exception as exc:
                    logger.warning("The check of the rows for %s failed: %s", rows.cache, type(exc).__name__)
            wake.wait(watch)
            wake.clear()

    if watch:
        threading.Thread(target=look_for_changes, daemon=True).start()

    def lineup():
        return sources["manager"].channels()

    def stations():
        """Antenna channels with the saved choices, plus the network each one carries."""
        rows, fresh = sources["antenna"].channels()
        rows = store.merge([{**r, "key": ANTENNA + r["number"]} for r in rows])
        for r in rows:
            r["guess"] = station_network(r["name"])
            r["choice"] = r["network"]
            r["network"] = None if r["choice"] == NO_NETWORK else r["choice"] or r["guess"]
        return rows, fresh

    def source_named(kind):
        if kind not in sources:
            raise HTTPException(404, "No such source")
        return sources[kind]

    def checked(work, *args):
        try:
            return work(*args)
        except ValueError as exc:
            raise HTTPException(422, str(exc))

    def viewer(person: int | None = None):
        """Who is watching. An older app doesn't say, and gets the first grown-up."""
        everybody = store.people()
        found = everybody[0] if person is None else next((p for p in everybody if p["id"] == person), None)
        if not found:
            raise HTTPException(404, "No such person")
        return found

    Viewer = Annotated[dict, Depends(viewer)]

    def grown_up(person: Viewer):
        if person["kids"]:
            raise HTTPException(403, "Not for kids")
        return person

    GrownUp = Annotated[dict, Depends(grown_up)]

    def for_kids():
        """A test for titles: what was decided on the page, or else whether it is in the kids' rows."""
        decided = {kind: store.kids_choices(kind) for kind in ("movie", "series")}
        automatic = kids_rows.ids()

        def suits(kind, number):
            choice = decided[kind].get(number)
            return choice["allowed"] if choice else (kind, number) in automatic

        return suits

    def may_watch(person, kind, number):
        if person["kids"] and not for_kids()(kind, number):
            raise HTTPException(404, f"No such {kind}")

    def keep_for_kids(person, kind, number):
        """A title a kid started stays allowed, so they can finish it after it leaves the rows."""
        may_watch(person, kind, number)
        if person["kids"] and number not in store.kids_choices(kind):
            store.save_kids_choice(kind, number, True, (kids_rows.title(kind, number) or {}).get("title"))

    def kids_channels(rows):
        """The ones allowed. A number that went to another channel since then doesn't count."""
        decided = store.kids_choices("channel")

        def allowed(r):
            choice = decided.get(r.get("key", r["number"]))
            return bool(choice) and choice["allowed"] and same_name(choice["name"] or "") == same_name(r["name"])

        return [r for r in rows if allowed(r)]

    def feed_channels():
        """Channels for the kids that aren't in the lineup, straight from the provider's feed."""
        rows = [
            {"number": "", "key": key, "name": choice["name"] or "Channel",
             "path": f"/api/tv/channels/{key.removeprefix(FEED)}/stream"}
            for key, choice in store.kids_choices("channel").items() if key.startswith(FEED) and choice["allowed"]
        ]
        return sorted(rows, key=lambda r: r["name"].lower())

    app.mount("/static", StaticFiles(directory=os.path.join(HERE, "static")), name="static")

    @app.get("/", include_in_schema=False)
    def home_page():
        """The buttons that people open from their phone's home screen."""
        return FileResponse(os.path.join(HERE, "static", "home.html"), headers={"Cache-Control": "no-cache"})

    @app.get("/settings", include_in_schema=False)
    def settings_page():
        return FileResponse(os.path.join(HERE, "static", "index.html"), headers={"Cache-Control": "no-cache"})

    @app.get("/watch", include_in_schema=False)
    def watch_page():
        return FileResponse(os.path.join(HERE, "static", "watch.html"), headers={"Cache-Control": "no-cache"})

    @app.api_route("/tv", methods=["GET", "HEAD"], include_in_schema=False)
    def tv_app():
        """The TV app that matches this server, on an address short enough to type with a remote."""
        own = os.path.join(data_dir, APK)       # for a build of your own
        if os.path.isfile(own):
            return FileResponse(own, media_type="application/vnd.android.package-archive", filename=APK)
        return RedirectResponse(f"{RELEASES}/download/v{updates.version}/{APK}", status_code=302)

    def channel_path(key):
        """Where IPTV Manager serves a channel of the lineup, or the whole address of an antenna channel."""
        if key.startswith(ANTENNA):
            return next((r["url"] for r in stations()[0] if r["key"] == key), None)
        row = next((r for r in lineup()[0] if r.get("key", r["number"]) == key), None) or adding.row(key)
        return row and (row.get("path") or "/auto/v" + urllib.parse.quote(row["number"], safe="."))

    def spoken():
        code = store.settings()["language"]
        return code, LANGUAGES[code]

    app.include_router(routes(player, grown_up, lambda: sources["manager"].address(), spoken, channel_path))

    @app.get("/health")
    def health():
        store.settings()
        return {"ok": True, "version": updates.version}

    @app.get("/api/update")
    def update():
        # The command that updates this install, when IPTV Manager came with it.
        return {**updates.state(), "command": os.environ.get("UPDATE_COMMAND", ""), "button": button.there(), "beta": updates.beta}

    @app.post("/api/update/check")
    def check_update(x_iptv_me: Annotated[str, Header()] = ""):
        # Like the update button: not for a page of another website.
        if not x_iptv_me:
            raise HTTPException(403, "Open IPTV Me's own page to check for updates")
        if not updates.on:
            raise HTTPException(409, "This server is set up not to check for updates")
        answered = updates.check()
        manager = None
        if sources["manager"].address():
            manager = {"answered": manager_updates.check(), **manager_update()}
        return {**update(), "answered": answered, "manager": manager}

    def manager_update():
        said = ask(sources["manager"].address(), "/api/update?beta=" + ("on" if updates.beta else "off"))
        return {**manager_updates.compare(said), "command": str(said.get("command") or "")[:200]}

    @app.get("/api/problems")
    def problems():
        """The subscriptions that the provider refuses, as IPTV Manager 0.11 or newer tells them."""
        said = ask(sources["manager"].address(), "/api/accounts/problems").get("problems")
        return {"problems": [{"name": str(one.get("name") or "")[:80], "message": str(one.get("message") or "")[:300],
                              "covered": one.get("covered") is True}
                             for one in (said if isinstance(said, list) else [])[:20] if isinstance(one, dict)]}

    def newer():
        """The apps that have a newer release. Both came with one install, so one press updates both."""
        both = (("IPTV Me", updates.state()), ("IPTV Manager", manager_update()))
        return [f"{name} {app['latest']}" for name, app in both if app["available"]]

    @app.get("/api/update/button")
    def update_button():
        if not button.there():
            return {"button": False}
        doing, message = button.state()
        return {"button": True, "doing": doing, "message": message, "newer": [] if doing == "working" else newer(),
                "command": os.environ.get("UPDATE_COMMAND", "")}

    @app.post("/api/update/button")
    def press_update(body: Press, x_iptv_me: Annotated[str, Header()] = ""):
        # A page of another website can't send this header, so it can't press the button from somebody's phone.
        if not x_iptv_me:
            raise HTTPException(403, "Open IPTV Me's own page to update")
        if not button.there():
            raise HTTPException(404, "This install has no update button")
        if button.state()[0] == "working":
            return {"doing": "working"}
        if not newer():
            raise HTTPException(409, "You already have the newest versions")
        if not body.anyway and (playing.now() or ask(sources["manager"].address(), "/api/active_streams").get("streams")):
            return {"doing": "watching"}
        try:
            button.press()
        except OSError as exc:
            logger.warning("The update button doesn't work: %s", type(exc).__name__)
            raise HTTPException(500, "The computer that hosts the apps can't be asked")
        return {"doing": "working"}

    @app.get("/api/people")
    def people():
        return {"people": store.people(), "pin": store.has_pin()}

    @app.post("/api/people")
    def add_person(body: Person):
        number = checked(store.add_person, body.name, body.kids)
        if body.kids:
            wake.set()          # make the kids' rows now
        return {"id": number}

    @app.put("/api/people/{person}")
    def rename_person(person: int, body: NewName):
        viewer(person)
        checked(store.rename_person, person, body.name)
        return {"ok": True}

    @app.delete("/api/people/{person}")
    def remove_person(person: int):
        viewer(person)
        checked(store.remove_person, person)
        return {"ok": True}

    @app.get("/api/characters")
    def characters():
        """The drawings to choose from for a profile."""
        return {"characters": [{"id": name, "picture": character_address(name)} for name in CHARACTERS]}

    @app.put("/api/people/{person}/character")
    def save_character(person: int, body: Character):
        viewer(person)
        checked(store.save_character, person, body.character)
        return {"ok": True}

    @app.put("/api/people/{person}/text")
    def save_text(person: int, body: TextSize):
        viewer(person)
        checked(store.save_text, person, body.text)
        return {"ok": True}

    async def photo_sent(request: Request):
        image = bytearray()
        async for part in request.stream():
            image += part
            if len(image) > PHOTO_MAX_BYTES:
                raise HTTPException(413, "That picture is too large")
        return bytes(image)

    @app.put("/api/people/{person}/photo")
    def save_photo(person: int, image: Annotated[bytes, Depends(photo_sent)]):
        viewer(person)
        checked(store.save_photo, person, image)
        return {"ok": True}

    @app.get("/api/people/{person}/photo")
    def photo(person: int):
        image = store.photo(person)
        if not image:
            raise HTTPException(404, "No photo")
        return Response(image, media_type="image/jpeg", headers={
            "Cache-Control": "private, max-age=31536000", "X-Content-Type-Options": "nosniff"})   # a new photo has a new address

    @app.put("/api/pin")
    def save_pin(body: Pin):
        checked(store.save_pin, body.pin)
        return {"ok": True}

    @app.post("/api/pin/check")
    def check_pin(body: Pin):
        return {"ok": pin_check.fits(body.pin)}

    @app.get("/api/kids")
    def kids():
        """Everything that can be allowed for the kids, and whether it is."""
        base, suits, nobody = sources["manager"].address(), for_kids(), 0
        rows = stations()[0] + store.merge(lineup()[0])
        allowed = {r.get("key", r["number"]) for r in kids_channels(rows)}
        out = {
            "channels": [
                {"id": r.get("key", r["number"]), "number": r["number"], "name": r["name"], "antenna": "key" in r,
                 "allowed": r.get("key", r["number"]) in allowed}
                for r in rows
            ],
            "feed": [{"id": r["key"], "name": r["name"], "allowed": True} for r in feed_channels()],
        }
        listed = set()
        for of, name, kind in ((library, "movies", "movie"), (shows, "series", "series")):
            decided = store.kids_choices(kind)
            out[name] = [
                {"id": r["id"], "title": r["title"], "year": r["year"], "allowed": suits(kind, r["id"])}
                for r in of.list(base, nobody)[name] if r["picked"] or r["id"] in decided
            ]
            listed |= {(kind, r["id"]) for r in out[name]}
        automatic = {(t["kind"], t["id"]): t for row in kids_rows.saved()["rows"] for t in row["titles"]}
        out["automatic"] = sorted((
            {"kind": kind, "id": number, "title": t["title"], "year": t["year"], "allowed": suits(kind, number)}
            for (kind, number), t in automatic.items() if (kind, number) not in listed
        ), key=lambda t: t["title"].lower())
        return out

    @app.get("/api/channels/find")
    def find_channels_to_add(person: GrownUp, request: Request, q: str = Query(max_length=100)):
        """Channels the provider has that aren't in the house list. Each one can be played, or added as a favorite."""
        rows = store.merge(lineup()[0])
        try:
            with newest.turn((request.client.host, person["id"], "channel")):
                found = adding.search(sources["manager"].address(), q, rows)
        except Replaced:
            raise HTTPException(409, "A newer search took its place")
        except Exception as exc:
            logger.warning("Search for channels failed: %s", type(exc).__name__)
            raise HTTPException(502, "IPTV Manager did not answer")
        mine = set(store.favorites(person["id"]))
        return {"channels": [{**r, "favorite": r["key"] in mine} for r in with_pictures(found, rows)]}

    def with_pictures(added, house):
        """An added channel borrows the picture of the house channel of the same name, or shows the provider's own."""
        images = {same_name(r["name"]): r.get("image") for r in house}
        return [{**r, "image": images.get(same_name(r["name"])) or r["image"]} for r in added]

    @app.get("/api/kids/find")
    def find_for_kids(q: str = Query(min_length=2, max_length=100)):
        """Channels anywhere in the provider's feed, to allow for the kids."""
        try:
            rows = search(sources["manager"].address(), q)
        except Exception as exc:
            logger.warning("Search for a kids' channel failed: %s", type(exc).__name__)
            raise HTTPException(502, "IPTV Manager did not answer")
        return {"channels": [
            {"id": f"{FEED}{r['id']}", "name": clean_name(r["name"]), "group": r.get("group") or ""}
            for r in rows if not NOT_FOR_KIDS.search(f"{r['name']} {r.get('group') or ''}")
        ]}

    @app.put("/api/kids/{kind}/{number}")
    def choose_for_kids(kind: Literal["channel", "movie", "series"], number: str, body: KidsChoice):
        name = body.name.strip() or None
        if kind != "channel":
            known_shape(number, 12, kind)
        elif number.startswith(FEED):
            known_shape(number.removeprefix(FEED), 12, "channel")
        else:
            rows = stations()[0] + lineup()[0]
            name = next((r["name"] for r in rows if r.get("key", r["number"]) == number), None)
            if name is None:
                raise HTTPException(404, "No such channel")
        store.save_kids_choice(kind, number, body.allowed, name)
        return {"ok": True}

    @app.get("/api/config")
    def config(person: Viewer):
        rows, fresh = lineup()
        antenna_rows, _ = stations()
        # HDHomeRun's guide has most antenna pictures. The rest borrow one from the IPTV channel of the same name.
        own = pictures.get(sources["antenna"].address()) if antenna_rows else {}
        images = {same_name(r["name"]): r.get("image") for r in rows}
        merged = store.merge(rows)
        if person["kids"]:
            # All of them are on the kids' home screen.
            feed = [{**r, "image": images.get(same_name(r["name"]))} for r in store.merge(feed_channels())]
            channels, antenna_rows = feed + kids_channels(merged), kids_channels(antenna_rows)
            favorites = {r.get("key", r["number"]) for r in channels + antenna_rows}
        else:
            channels = [r for r in merged if r["shown"]]
            antenna_rows = [r for r in antenna_rows if r["shown"]]
            added, favorites = adding.of(person["id"], merged)
            channels += with_pictures(store.merge(added), rows)
            favorites = list(favorites)
        found = auto_choices()

        def auto(r):
            """What the TV app uses for a channel without a picture mode of its own. Apps before 0.56 skip it."""
            choice = found.get((r.get("key", r["number"]), clean_name(r["name"])))
            return {"auto": {"preset": choice["preset"], "feed": choice["feed"]}} if choice else {}

        graded = grades()

        def grade(r):
            """How well the channel played lately, or null after too little viewing. Apps before 0.59 skip it."""
            return {"grade": grade_of(r, graded)}

        return {
            "version": updates.version,         # the TV app says so when it needs a newer server
            "beta": updates.beta,               # and offers this home new versions before everybody else
            "manager_url": sources["manager"].address(),
            "settings": store.settings(),
            "channels": [
                {**{k: r[k] for k in ("key", "path", "tag") if r.get(k) and (k != "tag" or "path" in r)}, "number": r["number"], "name": r["name"], "preset": r["preset"],
                 "favorite": r.get("key", r["number"]) in favorites, "image": r.get("image"), **auto(r), **grade(r)}
                for r in channels
            ],
            "antenna": [
                {**{k: r[k] for k in ("key", "number", "name", "url", "preset", "network")}, "favorite": r["key"] in favorites,
                 "image": own.get(r["number"]) or images.get(same_name(r["name"])), **grade(r)}
                for r in antenna_rows
            ],
            # The order a person chose for their favorites. The kids' channels have none.
            "favorites": [] if person["kids"] else favorites,
            "sports": [] if person["kids"] else [{"key": key, "name": sport["name"]} for key, sport in SPORTS.items()],
            "manager_ok": fresh,
            "cast": bool(tmdb_key),             # the TV app shows no Cast button without it
            "live_cast": bool(tmdb_key),        # nor one on live TV
            "playing": True,                    # the TV app says what it plays, for the page on the phone
            "like": bool(tmdb_key),             # and doesn't ask for titles like this one
            "text": person["text"],
            "helps": [name for name in store.helps(person) if name != "streaming" or not tmdb_key],
        }

    @app.put("/api/helps/{name}/hidden")
    def hide_help(name: str, person: Viewer):
        checked(store.hide_help, person["id"], name)
        return {"ok": True}

    def listings_of_added():
        """{"feed:123": [show, ...]} for the channels people added, except new ones whose listings are on their way."""
        listings = added_listings.shows(sources["manager"].address())
        return {key: listings[c["provider_name"]] for key, c in store.added_channels().items() if c["provider_name"] in listings}

    @app.get("/api/guide")
    def guide(person: Viewer):
        """Listings by channel key ("9", "ant:8.1" or "feed:123"), from what is on now to a day ahead. No listings, no key,
        except that an added channel gets an empty list once it is known to have none."""
        now = time.time()
        out = {}

        def coming(listed):
            return [s for s in listed if s["end"] > now and s["start"] < now + GUIDE_HOURS * 3600]

        for kind, rows in (("antenna", stations()[0]), ("manager", store.merge(lineup()[0]))):
            shown = kids_channels(rows) if person["kids"] else [r for r in rows if r["shown"]]
            listings = guides[kind].shows(sources[kind].address()) if shown else {}
            for r in shown:
                if soon := coming(listings.get(r["number"], ())):
                    out[r.get("key", r["number"])] = soon
        added = [] if person["kids"] else adding.of(person["id"], store.merge(lineup()[0]))[0]
        if added:
            listings = listings_of_added()
            out.update((r["key"], coming(listings[r["key"]])) for r in added if r["key"] in listings)
        return {"channels": out}

    def source_state(kind, address, ok, rows):
        state = {"address": address, "ok": ok, "channels": len(rows)}
        if kind == "antenna":
            state["tuners"] = nearby.tuners(address) if ok and address else None
        return state

    @app.get("/api/source/{kind}")
    def source(kind: str):
        src = source_named(kind)
        rows, fresh = src.channels()
        return source_state(kind, src.address(), fresh, rows)

    @app.post("/api/source/manager/find")
    def find_manager(request: Request):
        """Every IPTV Manager on the network that this page was opened on."""
        host = request.url.hostname
        return {"found": nearby.find(host), "looked": bool(nearby.around(host))}

    @app.post("/api/source/antenna/find")
    def find_antenna(request: Request):
        """Every HDHomeRun on the network that this page was opened on."""
        host = request.url.hostname
        return {"found": nearby.find_antennas(host), "looked": bool(nearby.around(host))}

    @app.post("/api/source/{kind}/test")
    def test_source(kind: str, body: Address):
        src = source_named(kind)
        base = checked(check_address, body.address)
        return {"address": base, "channels": len(checked(src.read, base))}

    @app.put("/api/source/{kind}")
    def save_source(kind: str, body: Address):
        """Saves only an address that works, so a typo can't cut the TV off."""
        src = source_named(kind)
        if kind == "antenna" and not body.address.strip():
            src.save("", [])                            # an antenna is optional
            return source_state(kind, "", False, [])
        base = checked(check_address, body.address)
        if kind == "manager" and body.inside:
            inside = checked(check_address, body.inside)
            rows = checked(src.read, inside)
            store.save_inside(base, inside)
            use(base, inside)
        else:
            rows = checked(src.read, base)
        src.save(base, rows)
        return source_state(kind, base, True, rows)

    @app.get("/api/tmdb")
    def tmdb_state():
        """Whether there is a TMDB key, and whether it comes from .env. Never the key itself."""
        return {"set": bool(tmdb_key), "fixed": key_from_env}

    @app.put("/api/tmdb")
    def save_tmdb(body: Key):
        """Saves only a key that works. The streaming rows start to build right away."""
        nonlocal tmdb_key
        if key_from_env:
            raise HTTPException(409, "The TMDB key is in the file .env. Change it there.")
        key = checked(check_key, tmdb, body.key)
        store.save_tmdb_key(key)
        tmdb_key = streaming.key = kids_rows.key = cast.key = key
        streaming.retry = kids_rows.retry = 0
        wake.set()
        return tmdb_state()

    @app.get("/api/sports")
    def sports():
        return SPORTS

    @app.put("/api/teams/{sport}/{code}")
    @app.delete("/api/teams/{sport}/{code}")
    def choose_team(sport: str, code: str, person: GrownUp, request: Request):
        """One team, for the whole house. The TV app chooses them one by one."""
        checked(store.save_team, sport, code, request.method == "PUT")
        return {"ok": True}

    @app.get("/api/games/{sport}")
    def sport_games(sport: str, person: GrownUp):
        if sport not in SPORTS:
            raise HTTPException(404, "Unknown sport")
        rows, _ = lineup()
        shown = [r for r in stations()[0] if r["shown"]]
        listings = {kind: guides[kind].shows(sources[kind].address(), wait=False) for kind in guides} if sport in REGIONAL_SPORTS else {}
        return games.list(sport, sources["manager"].address(), rows, store.settings()["teams"][sport], shown, listings)

    @app.get("/api/services")
    def services():
        return {service: name for service, name, _ in SERVICES}

    def suitable(of, name, kind, person):
        """A list for this person: the kids get only what suits them."""
        found = of.list(sources["manager"].address(), person["id"])
        if person["kids"]:
            suits = for_kids()
            found[name] = [row for row in found[name] if suits(kind, row["id"])]
        return found

    @app.get("/api/movies")
    def movie_list(person: Viewer):
        return suitable(library, "movies", "movie", person)

    @app.get("/api/search")
    def search_everything(person: GrownUp, request: Request, kind: Literal["movie", "series"],
                          q: str = Query(max_length=100)):
        """Everything the provider has that fits the words typed."""
        base = sources["manager"].address()
        try:
            with newest.turn((request.client.host, person["id"], kind)):
                titles = finder.search(base, kind, q)
        except Replaced:
            raise HTTPException(409, "A newer search took its place")
        except Exception as exc:
            logger.warning("Search failed: %s", type(exc).__name__)
            raise HTTPException(502, "IPTV Manager did not answer")
        return {"titles": with_library(titles, library, shows, base, person["id"])}

    @app.get("/api/movies/{number}")
    def one_movie(number: str, person: Viewer):
        known_shape(number, 12, "movie")
        may_watch(person, "movie", number)
        found = library.one(sources["manager"].address(), number, person["id"])
        if not found:
            raise HTTPException(404, "No such movie")
        return found

    @app.put("/api/movies/{number}/place")
    def movie_place(number: str, body: Place, person: Viewer):
        """Where a movie was left. Past the end credits it counts as watched, so it leaves Continue watching."""
        known_shape(number, 12, "movie")
        keep_for_kids(person, "movie", number)
        library.remember(number)
        store.save_movie_place(person["id"], number, body.position, body.length)
        return {"ok": True}

    def save_pick(kind, number, what, on):
        known_shape(number, 12, what)
        try:
            pick(sources["manager"].address(), kind.kind, number, on)
        except urllib.error.HTTPError as exc:
            raise HTTPException(404 if exc.code == 404 else 502, f"IPTV Manager could not change the {what}")
        except Exception as exc:
            logger.warning("Changing the picked %s failed: %s", kind.kind, type(exc).__name__)
            raise HTTPException(502, "IPTV Manager did not answer")
        kind.look_again()
        return {"ok": True}

    @app.put("/api/movies/{number}/picked")
    def add_movie(number: str, person: GrownUp):
        return save_pick(library, number, "movie", True)

    @app.put("/api/series/{number}/picked")
    def add_series(number: str, person: GrownUp):
        return save_pick(shows, number, "series", True)

    @app.delete("/api/movies/{number}/picked")
    def remove_movie(number: str, person: GrownUp):
        return save_pick(library, number, "movie", False)

    @app.delete("/api/series/{number}/picked")
    def remove_series(number: str, person: GrownUp):
        return save_pick(shows, number, "series", False)

    @app.put("/api/{kind}/{number}/watchlist")
    def list_title(kind: Literal["movies", "series"], number: str, person: Viewer):
        """Put a title on this person's own watchlist. IPTV Manager isn't told."""
        what = "movie" if kind == "movies" else "series"
        known_shape(number, 12, what)
        keep_for_kids(person, what, number)
        if not (library if kind == "movies" else shows).remember(number):
            raise HTTPException(404, f"No such {what}")
        store.save_listed(person["id"], kind, number, True)
        return {"ok": True}

    @app.delete("/api/{kind}/{number}/watchlist")
    def unlist_title(kind: Literal["movies", "series"], number: str, person: Viewer):
        store.save_listed(person["id"], kind, number, False)
        return {"ok": True}

    @app.put("/api/{kind}/{number}/put-away")
    def put_title_away(kind: Literal["movies", "series"], number: str, person: Viewer):
        """Take a title out of Continue watching. It comes back when this person plays it again, or when a new episode gets a NEW badge."""
        known_shape(number, 12, "movie" if kind == "movies" else "series")
        store.save_put_away(person["id"], kind, number, True)
        return {"ok": True}

    @app.delete("/api/{kind}/{number}/put-away")
    def bring_title_back(kind: Literal["movies", "series"], number: str, person: Viewer):
        store.save_put_away(person["id"], kind, number, False)
        return {"ok": True}

    @app.get("/api/streaming")
    def streaming_rows(person: Viewer):
        """What is popular and new on each streaming service. No rows without a TMDB key."""
        base = sources["manager"].address()
        if person["kids"]:
            suits = for_kids()
            reply = kids_rows.list(library, shows, base, person["id"], lambda title: suits(title["kind"], title["id"]))
            row, coming = because.row(base, person["id"], suits)
        else:
            reply = streaming.list(library, shows, base, person["id"])
            row, coming = because.row(base, person["id"])
        if row:
            finder.keep(row["titles"])
            reply["rows"].insert(0, {**row, "titles": with_library(row["titles"], library, shows, base, person["id"])})
            reply["credit"] = CREDIT
        return {**reply, "loading": reply["loading"] or coming}

    @app.get("/api/series")
    def series_rows(person: Viewer):
        return suitable(shows, "series", "series", person)

    @app.get("/api/series/{number}")
    def one_series(number: str, person: Viewer):
        may_watch(person, "series", number)
        found = shows.one(sources["manager"].address(), number, person["id"])
        if not found:
            raise HTTPException(404, "No such series")
        return with_words(found)

    def with_words(show):
        """
        The series with what TMDB knows: the size of each season, and episode names and plots where the
        provider has none. Never waits long for them.
        """
        if not tmdb_key or not show["episodes"]:
            return show
        seasons = {ep["season"] for ep in show["episodes"] if blank(ep)}
        sizes = asking.submit(cast.season_sizes, show)
        words = asking.submit(cast.episodes, show, seasons) if seasons else None
        until = time.monotonic() + EPISODES_WAIT_SECONDS

        def answer(job, nothing):
            try:
                return job.result(max(0, until - time.monotonic())) if job else nothing
            except Exception as exc:
                logger.warning("Asking TMDB for episodes failed: %s", type(exc).__name__)
                return nothing

        known, coming = answer(words, {}), show["next"]
        return {**show, "sizes": answer(sizes, []), "episodes": [filled(ep, known) for ep in show["episodes"]],
                "next": filled(coming, known) if coming else None}

    @app.put("/api/series/{number}/episodes/{episode}/place")
    def episode_place(number: str, episode: str, body: Place, person: Viewer):
        known_shape(number, 12, "series")
        known_shape(episode, 15, "episode")
        keep_for_kids(person, "series", number)
        shows.remember(number)
        store.save_episode_place(person["id"], number, episode, body.position, body.length, STARTED_SECONDS, FINISHED_PART)
        return {"ok": True}

    @app.put("/api/series/{number}/episodes/{episode}/watched")
    def episode_watched(number: str, episode: str, body: Watched, person: Viewer):
        known_shape(number, 12, "series")
        known_shape(episode, 15, "episode")
        keep_for_kids(person, "series", number)
        shows.remember(number)
        store.mark_episode(person["id"], number, episode, body.watched)
        return {"ok": True}

    @app.get("/api/settings")
    def settings():
        return store.settings()

    @app.put("/api/settings")
    def save_settings(body: Settings):
        saved = checked(store.save_settings, body.changes)
        if "language" in body.changes:
            wake.set()          # make the streaming rows again now
        updates.follow(saved["beta"])
        manager_updates.follow(saved["beta"])
        return saved

    @app.post("/api/settings/reset")
    def reset(body: Reset):
        if not body.confirm:
            raise HTTPException(422, "confirm must be true")
        return store.reset_settings()

    def with_fans(rows):
        """Channels with who has each one on their home screen. The kids have all of theirs there."""
        house = store.merge(lineup()[0])
        fans = {person["id"]: adding.of(person["id"], house)[1] for person in store.people() if not person["kids"]}
        return [{**r, "favorites": [person for person, has in fans.items() if r.get("key", r["number"]) in has]} for r in rows]

    @app.get("/api/channels")
    def channels():
        rows, fresh = lineup()
        graded = grades()
        stopping = any(g["tip"] == tuning.MOST_STOP for g in graded.values())
        return {"channels": [{**r, "grade": grade_of(r, graded)} for r in with_fans(store.merge(rows))], "manager_ok": fresh,
                "notice": tuning.MOST_STOP if stopping else None}

    @app.get("/api/antenna")
    def antenna_channels():
        rows, fresh = stations()
        graded = grades()
        return {"channels": [{**r, "grade": grade_of(r, graded)} for r in with_fans(rows)], "ok": fresh}

    def saved_keys(person, numbers):
        """What is saved behind these favorites. A house channel can stand in for one that the person added."""
        behind = adding.of(person["id"], store.merge(lineup()[0]))[1]
        return [key for number in numbers for key in behind.get(number, [number])]

    @app.put("/api/channels/{number}")
    def channel(number: str, body: ChannelChange, person: Viewer):
        changes = body.model_dump(exclude_unset=True)
        if changes.get("shown", True) is None:
            raise HTTPException(422, "shown must be true or false")
        if len(number) > 20:
            raise HTTPException(422, "channel number is too long")
        favorite = changes.pop("favorite", None)
        if favorite is not None and person["kids"]:
            raise HTTPException(403, "Not for kids")
        if changes:
            checked(store.save_channel, number, changes)
        if favorite and number.startswith(FEED):
            if not adding.add(person["id"], number):
                raise HTTPException(404, "Search for the channel again")
            added_listings.shows(sources["manager"].address())      # start on its listings now
        elif favorite:
            store.save_favorite(person["id"], number, True)
        elif favorite is not None:
            for key in saved_keys(person, [number]):
                store.save_favorite(person["id"], key, False)
        return {"ok": True}

    @app.get("/api/favorites")
    def favorites(person: GrownUp):
        """This person's favorites in their order, without the hidden channels."""
        house = store.merge(lineup()[0])
        added, mine = adding.of(person["id"], house)
        rows = {r.get("key", r["number"]): r for r in stations()[0] + house if r["shown"]} | {r["key"]: r for r in added}
        return {"channels": [{"key": key, "number": rows[key]["number"], "name": rows[key]["name"], "antenna": key.startswith("ant:")}
                             for key in mine if key in rows]}

    @app.put("/api/favorites")
    def order_favorites(body: FavoriteOrder, person: GrownUp):
        store.order_favorites(person["id"], saved_keys(person, body.channels))
        return {"ok": True}

    @app.post("/api/sessions")
    def session(body: Session):
        if body.preset not in PRESETS:
            raise HTTPException(422, "preset must be FAST, BALANCED or SMOOTH")
        store.save_session(body.model_dump())
        return {"ok": True}

    def from_tmdb(work, *args):
        if not tmdb_key:
            raise HTTPException(404, "No TMDB key")
        try:
            return work(*args)
        except Exception as exc:
            logger.warning("Asking TMDB failed: %s", type(exc).__name__)     # the message can hold the key
            raise HTTPException(502, "TMDB did not answer")

    def on_channel(person, key, start=None):
        """A channel and its show that started then, or else the one on now. Without listings there is no show."""
        def show_of(listed):
            now = time.time()
            show = next((s for s in listed if s["start"] == start), None)
            return show or next((s for s in listed if s["start"] <= now < s["end"]), None)

        for kind, rows in (("antenna", stations()[0]), ("manager", store.merge(lineup()[0]))):
            rows = kids_channels(rows) if person["kids"] else rows
            channel = next((r for r in rows if r.get("key", r["number"]) == key), None)
            if channel:
                return channel, show_of(guides[kind].shows(sources[kind].address(), wait=False).get(channel["number"], ()))
        channel = None if person["kids"] else adding.row(key)
        return channel, show_of(listings_of_added().get(key, ())) if channel else None

    def cast_on_air(show):
        return from_tmdb(cast.on_air, show) if show else []

    @app.get("/api/cast/live")
    def cast_of_live(person: Viewer, channel: str = Query(max_length=20), start: int | None = None):
        """Who plays in the show on a channel, as far as the listings tell what it is."""
        found, show = on_channel(person, channel, start)
        if not found:
            raise HTTPException(404, "No such channel")
        return {"groups": cast_on_air(show), "credit": CREDIT}

    @app.put("/api/playing/{tv}")
    def tv_plays(tv: Annotated[str, Path(min_length=8, max_length=64)], body: OnTv, person: Viewer):
        playing.says(tv, {**body.model_dump(), "person": person["id"]})
        return {"ok": True}

    @app.delete("/api/playing/{tv}")
    def tv_stopped(tv: Annotated[str, Path(max_length=64)]):
        playing.says(tv, None)
        return {"ok": True}

    def person_with(number):
        return next((p for p in store.people() if p["id"] == number), None)

    @app.get("/api/playing")
    def on_the_tvs():
        """What every TV plays. For a channel, that is the show on now."""
        out, names = [], store.tv_names()
        for tv, what in playing.now().items():
            person = person_with(what["person"])
            if not person:
                continue
            row = {"id": tv, "tv": names.get(what["tv"], what["tv"]), "person": person["name"], "kind": what["kind"],
                   "title": what["title"], "detail": what["detail"], "start": None}
            if what["kind"] == "live":
                _, show = on_channel(person, what["id"])
                if show:
                    row.update(title=show["title"], detail=" · ".join(x for x in (show["episode"], what["title"]) if x), start=show["start"])
            out.append(row)
        return {"playing": out, "cast": bool(tmdb_key)}

    @app.put("/api/playing/{tv}/name")
    def name_tv(tv: str, body: TvName):
        """What the family calls this TV. Two TVs that give themselves the same name share it."""
        what = playing.now().get(tv)
        if not what:
            raise HTTPException(404, "That TV plays nothing now")
        store.name_tv(what["tv"], body.name)
        return {"ok": True}

    @app.get("/api/playing/{tv}/cast")
    def cast_on_tv(tv: str):
        """Who plays in what this TV plays."""
        what = playing.now().get(tv)
        person = person_with(what["person"]) if what else None
        if not person:
            raise HTTPException(404, "That TV plays nothing now")
        groups = []
        if what["kind"] == "live":
            groups = cast_on_air(on_channel(person, what["id"])[1])
        elif what["kind"] != "game":
            known_shape(what["id"], 12, what["kind"])
            title = one_title(sources["manager"].address(), what["kind"], what["id"], person["id"])
            groups = from_tmdb(cast.of, what["kind"], title, what["season"], what["episode"]) if title else []
        return {"groups": groups, "credit": CREDIT}

    def remote_is_on():
        if not store.settings()["remote"]:
            raise HTTPException(404, "The remote is turned off in the settings")

    def own_page(x_iptv_me: Annotated[str, Header()] = ""):
        # Other websites can't send this header, so a page somewhere else can't press buttons here.
        if not x_iptv_me:
            raise HTTPException(403, "Only the IPTV Me page and the TV app can do this")

    @app.put("/api/versions/tv", dependencies=[Depends(own_page)])
    def say_version(body: TvVersion):
        store.save_tv_version(body.tv, body.version)
        return {"ok": True}

    @app.get("/api/versions")
    def versions():
        """Every part that has updates of its own: this server, IPTV Manager, and the app on each TV."""
        mine = updates.state()
        names, said = store.tv_names(), store.tv_versions()
        # An app from before 0.59 doesn't say its version. It shows while it's open.
        silent = {*remote.tvs().values(), *(what["tv"] for what in playing.now().values())} - set(said)
        tvs = [{"name": names.get(tv, tv), **updates.tv(version)} for tv, version in [*said.items(), *((tv, None) for tv in silent)]]
        return {"server": {key: mine[key] for key in ("version", "latest", "available")},
                "manager": manager_update() if sources["manager"].address() else None,
                "tvs": sorted(tvs, key=lambda tv: tv["name"].casefold()),
                "button": button.there(), "command": os.environ.get("UPDATE_COMMAND", "")}

    @app.get("/api/remote")
    def remote_tvs():
        """The TVs that the remote can reach: those with the app open."""
        if not store.settings()["remote"]:
            return {"on": False, "tvs": []}
        names, plays = store.tv_names(), playing.now()
        # The page needs to know whether Play/Pause does anything: TV apps before 0.57 can't pause live TV.
        return {"on": True, "tvs": [{"id": tv, "name": names.get(name, name), "kind": plays[tv]["kind"] if tv in plays else None,
                                     "pauses": tv in plays and (plays[tv]["kind"] in ("movie", "series") or plays[tv]["pauses"])}
                                    for tv, name in remote.tvs().items()]}

    # These two are async because a TV waits in the first one. A waiting TV must not use up a thread.
    @app.get("/api/remote/{tv}", dependencies=[Depends(own_page), Depends(remote_is_on)])
    async def remote_listen(request: Request, tv: Annotated[str, Path(min_length=8, max_length=64)], name: Annotated[str, Query(min_length=1, max_length=60)]):
        """For the TV app: what was tapped. The answer waits for a tap."""
        try:
            return {"taps": await remote.listen(tv, name, request.is_disconnected)}
        except Full:
            raise HTTPException(503, "Too many TVs")

    @app.post("/api/remote/{tv}", dependencies=[Depends(own_page), Depends(remote_is_on)])
    async def remote_tap(tv: Annotated[str, Path(max_length=64)], body: Tap):
        if not remote.tap(tv, {"key": body.key} if body.key else {"search": body.search}):
            raise HTTPException(404, "IPTV Me isn't open on that TV")
        return {"ok": True}

    @app.get("/api/lookup")
    def look_up(person: GrownUp, q: str = Query(min_length=2, max_length=100)):
        """Any movie, series or actor by name, also when the provider doesn't have it."""
        return {**from_tmdb(cast.lookup, q.strip()), "credit": CREDIT}

    @app.get("/api/lookup/{kind}/{number}")
    def cast_by_number(kind: Literal["movie", "series"], number: str, person: GrownUp):
        """Who plays in a title, by its number at TMDB."""
        known_shape(number, 10, kind)
        return {"groups": from_tmdb(cast.faces, kind, number), "credit": CREDIT}

    @app.get("/api/cast/{kind}/{number}")
    def cast_of(kind: Literal["movie", "series"], number: str, person: Viewer,
                season: int | None = Query(None, ge=0, le=9999), episode: int | None = Query(None, ge=0, le=99999)):
        """Who plays in a title. With a season and an episode, its guest stars come along."""
        known_shape(number, 12, kind)
        may_watch(person, kind, number)
        title = one_title(sources["manager"].address(), kind, number, person["id"])
        if not title:
            raise HTTPException(404, f"No such {kind}")
        return {"groups": from_tmdb(cast.of, kind, title, season, episode), "credit": CREDIT}

    @app.get("/api/like/{kind}/{number}")
    def like_this(kind: Literal["movie", "series"], number: str, person: Viewer):
        """Titles like this one that the provider has."""
        known_shape(number, 12, kind)
        may_watch(person, kind, number)
        base = sources["manager"].address()
        title = one_title(base, kind, number, person["id"])
        if not title:
            raise HTTPException(404, f"No such {kind}")
        titles = from_tmdb(cast.like, base, kind, title)
        if person["kids"]:
            suits = for_kids()
            titles = [t for t in titles if suits(t["kind"], t["id"])]
        finder.keep(titles)
        return {"titles": with_library(titles, library, shows, base, person["id"]), "credit": CREDIT}

    @app.get("/api/actors/{number}")
    def one_actor(number: str, person: Viewer):
        """One person and their roles. Roles the provider has come with a number, and can be opened."""
        known_shape(number, 10, "actor")
        base = sources["manager"].address()
        found = from_tmdb(cast.person, base, number)
        if not found:
            raise HTTPException(404, "No such actor")
        roles = found.pop("roles")
        if person["kids"]:
            suits = for_kids()
            roles = [role for role in roles if role["id"] and suits(role["kind"], role["id"])]
        finder.keep([{k: v for k, v in role.items() if k not in ("character", "tmdb")} for role in roles if role["id"]])
        owned = iter(with_library([role for role in roles if role["id"]], library, shows, base, person["id"]))
        roles = [next(owned) if role["id"] else role for role in roles]
        return {**found, "groups": grouped(roles), "credit": CREDIT}

    def auto_choices():
        return tuning.learned(store.viewing(2 * tuning.DAYS), store.settings()["default_preset"])

    def grade_of(r, graded):
        return graded.get((r.get("key", r["number"]), clean_name(r["name"])))

    def grades():
        """How well each channel played in the last two weeks. No grade before half an hour of viewing."""
        chosen = {number: c["preset"] for number, c in store.channel_choices().items() if c["preset"]}
        return tuning.grades(store.viewing(2 * tuning.DAYS, antenna=True), chosen, store.settings()["default_preset"])

    @app.get("/api/auto")
    def auto_list():
        """The channels that Auto plays another way because they kept stopping. Not those with a picture mode of their own."""
        chosen = {number for number, c in store.channel_choices().items() if c["preset"]}
        rows = [{"key": key, "name": name, **choice} for (key, name), choice in auto_choices().items() if key not in chosen]
        return sorted(rows, key=lambda r: (-r["feed"], r["name"]))

    @app.delete("/api/auto/{key}")
    def forget(key: str):
        if len(key) > 20:
            raise HTTPException(422, "channel number is too long")
        store.forget_viewing(key)
        return {"ok": True}

    @app.get("/api/history")
    def history():
        return store.history()

    return app


def from_env():
    """The real app, started by uvicorn --factory. Tests build their own on a temp folder."""
    looks = os.environ.get("UPDATE_CHECK", "on").strip().lower() != "off"
    return create_app(os.path.join(HERE, "data"), os.environ.get("IPTV_MANAGER_URL", ""), watch=WATCH_SECONDS,
                      tmdb_key=os.environ.get("TMDB_KEY", "").strip(),
                      updates=Updates(on=looks), manager_updates=Updates(on=looks, app=MANAGER),
                      button=Button(os.environ.get("UPDATE_BUTTON", "")))
