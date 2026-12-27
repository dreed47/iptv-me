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
from typing import Literal

from fastapi import FastAPI, HTTPException, Query
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from finding import Finder, fetch_found
from games import Games, fetch_schedule, fetch_search, station_network
from guide import Guide
from movies import DETAILS_PAUSE_SECONDS, FINISHED_PART, STARTED_SECONDS, WATCH_SECONDS, Movies, add_title, fetch_movie, fetch_movies
from series import Series, fetch_series, fetch_series_list
from store import ANTENNA, NO_NETWORK, PRESETS, SERVICES, SPORTS, Store, check_address
from streaming import Streaming, fetch_tmdb, find_titles, with_library

logger = logging.getLogger("uvicorn.error")
HERE = os.path.dirname(os.path.abspath(__file__))
LINEUP_FRESH_SECONDS = 60
LINEUP_MAX_BYTES = 5_000_000
PICTURES_FRESH_SECONDS = 24 * 3600
PICTURES_RETRY_SECONDS = 600
GUIDE_MAX_BYTES = 40_000_000
MANAGER_GUIDE_FRESH_SECONDS = 1800
ANTENNA_GUIDE_FRESH_SECONDS = 6 * 3600
GUIDE_HOURS = 24


def clean_name(raw):
    """"US: MOTORTREND HD" becomes "MOTORTREND HD". Keep in step with cleanName in Server.kt."""
    name = re.sub(r"^(24/7|[A-Z&]{2,5}): *(: *)?", "", raw)
    return re.sub("[\u1d2c-\u1d6a]+", "", name).strip() or raw


def get_lineup(base):
    with urllib.request.urlopen(f"{base}/lineup.json", timeout=8) as response:
        return json.loads(response.read(LINEUP_MAX_BYTES))


def fetch_lineup(base):
    return parse_lineup(get_lineup(base))


def parse_lineup(rows):
    """ImageURL already has the pictures chosen on IPTV Manager's Logos page."""
    return [
        {"number": str(r["GuideNumber"]), "name": clean_name(r["GuideName"]), "image": web_address(r.get("ImageURL"))}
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
    with urllib.request.urlopen(f"{base}/epg.xml", timeout=30) as response:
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
        if not rows:
            raise ValueError("It answered, but its channel list is empty")
        return rows

    def save(self, address, rows):
        with self.lock:
            self.store.save_address(self.kind, address)
            self.store.cache_put(self.cache, rows)
            self.at, self.ok = time.monotonic(), bool(rows)


class Settings(BaseModel):
    changes: dict


class ChannelChange(BaseModel):
    shown: bool | None = None
    preset: str | None = None
    network: str | None = None
    favorite: bool | None = None


class Order(BaseModel):
    numbers: list[str] = Field(max_length=5000)
    antenna: bool = False


class Reset(BaseModel):
    confirm: bool


class Address(BaseModel):
    address: str = Field(max_length=300)


class Session(BaseModel):
    id: str = Field(min_length=8, max_length=64)
    number: str = Field(min_length=1, max_length=20)
    name: str = Field(max_length=200)
    preset: str
    watched: float = Field(ge=0, le=7 * 86400)
    stops: int = Field(ge=0, le=100_000)
    stopped: float = Field(ge=0, le=7 * 86400)


class Place(BaseModel):
    position: float = Field(ge=0, le=7 * 86400)
    length: float = Field(gt=0, le=7 * 86400)


class Watched(BaseModel):
    watched: bool


def known_shape(number, digits, what):
    if not (number.isascii() and number.isdigit() and len(number) <= digits):
        raise HTTPException(404, f"No such {what}")


def create_app(data_dir, manager_url, fetch=fetch_lineup, antenna=fetch_antenna, schedule=fetch_schedule, search=fetch_search,
               pictures=fetch_pictures, manager_guide=fetch_manager_guide, antenna_guide=fetch_antenna_guide,
               movies=fetch_movies, movie=fetch_movie, movie_pause=DETAILS_PAUSE_SECONDS,
               series_list=fetch_series_list, series=fetch_series, watch=0,
               tmdb_key="", tmdb=fetch_tmdb, find=find_titles, add=add_title,
               found=fetch_found):
    app = FastAPI(title="IPTV Me", docs_url=None, redoc_url=None)
    app.add_middleware(GZipMiddleware, minimum_size=10_000)     # a day of listings is large, and mostly repeats
    store = Store(os.path.join(data_dir, "iptv-me.db"))
    games = Games(store, schedule, search)
    pictures = Pictures(store, pictures)
    streaming = Streaming(store, tmdb_key, tmdb, find)
    finder = Finder(store, found)

    def not_picked(kind):
        return lambda number: streaming.title(kind, number) or finder.title(kind, number)

    library = Movies(store, movies, movie, movie_pause, not_picked("movie"))
    shows = Series(store, series_list, series, movie_pause, not_picked("series"))
    guides = {
        "manager": Guide(store, "manager", manager_guide, MANAGER_GUIDE_FRESH_SECONDS),
        "antenna": Guide(store, "antenna", antenna_guide, ANTENNA_GUIDE_FRESH_SECONDS),
    }
    sources = {
        "manager": Source(store, "manager", "IPTV Manager", fetch, manager_url),
        "antenna": Source(store, "antenna", "an HDHomeRun", antenna),
    }

    wake = threading.Event()

    def look_for_changes():
        """Keep movies and series up to date while no TV is asking for them."""
        while True:
            for kind in (library, shows):
                try:
                    kind.picked(sources["manager"].address())
                except Exception as exc:
                    logger.warning("The check for new %s failed: %s", kind.kind, type(exc).__name__)
            try:
                streaming.refresh(sources["manager"].address(), library.refreshed)
            except Exception as exc:
                logger.warning("The check of the streaming rows failed: %s", type(exc).__name__)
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

    app.mount("/static", StaticFiles(directory=os.path.join(HERE, "static")), name="static")

    @app.get("/", include_in_schema=False)
    def page():
        return FileResponse(os.path.join(HERE, "static", "index.html"), headers={"Cache-Control": "no-cache"})

    @app.get("/health")
    def health():
        store.settings()
        return {"ok": True}

    @app.get("/api/config")
    def config():
        rows, fresh = lineup()
        antenna_rows, _ = stations()
        # HDHomeRun's guide has most antenna pictures. The rest borrow one from the IPTV channel of the same name.
        own = pictures.get(sources["antenna"].address()) if antenna_rows else {}
        images = {same_name(r["name"]): r.get("image") for r in rows}
        return {
            "manager_url": sources["manager"].address(),
            "settings": store.settings(),
            "channels": [
                {"number": r["number"], "name": r["name"], "preset": r["preset"], "favorite": r["favorite"], "image": r.get("image")}
                for r in store.merge(rows) if r["shown"]
            ],
            "antenna": [
                {**{k: r[k] for k in ("key", "number", "name", "url", "preset", "network", "favorite")},
                 "image": own.get(r["number"]) or images.get(same_name(r["name"]))}
                for r in antenna_rows if r["shown"]
            ],
            "sports": [{"key": key, "name": sport["name"]} for key, sport in SPORTS.items()],
            "manager_ok": fresh,
        }

    @app.get("/api/guide")
    def guide():
        """Listings by channel key ("9" or "ant:8.1"), from what is on now to a day ahead. No listings, no key."""
        now = time.time()
        out = {}
        for kind, rows in (("antenna", stations()[0]), ("manager", store.merge(lineup()[0]))):
            shown = [r for r in rows if r["shown"]]
            shows = guides[kind].shows(sources[kind].address()) if shown else {}
            for r in shown:
                coming = [s for s in shows.get(r["number"], ()) if s["end"] > now and s["start"] < now + GUIDE_HOURS * 3600]
                if coming:
                    out[r.get("key", r["number"])] = coming
        return {"channels": out}

    @app.get("/api/source/{kind}")
    def source(kind: str):
        src = source_named(kind)
        rows, fresh = src.channels()
        return {"address": src.address(), "ok": fresh, "channels": len(rows)}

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
            return {"address": "", "ok": False, "channels": 0}
        base = checked(check_address, body.address)
        rows = checked(src.read, base)
        src.save(base, rows)
        return {"address": base, "ok": True, "channels": len(rows)}

    @app.get("/api/sports")
    def sports():
        return SPORTS

    @app.get("/api/games/{sport}")
    def sport_games(sport: str):
        if sport not in SPORTS:
            raise HTTPException(404, "Unknown sport")
        rows, _ = lineup()
        shown = [r for r in stations()[0] if r["shown"]]
        return games.list(sport, sources["manager"].address(), rows, store.settings()["teams"][sport], shown)

    @app.get("/api/services")
    def services():
        return {service: name for service, name, _ in SERVICES}

    @app.get("/api/movies")
    def movie_list():
        return library.list(sources["manager"].address())

    @app.get("/api/search")
    def search_everything(kind: Literal["movie", "series"], q: str = Query(max_length=100)):
        """Everything the provider has that fits the words typed."""
        base = sources["manager"].address()
        try:
            titles = finder.search(base, kind, q)
        except Exception as exc:
            logger.warning("Search failed: %s", type(exc).__name__)
            raise HTTPException(502, "IPTV Manager did not answer")
        return {"titles": with_library(titles, library, shows, base)}

    @app.get("/api/movies/{number}")
    def one_movie(number: str):
        known_shape(number, 12, "movie")
        found = library.one(sources["manager"].address(), number)
        if not found:
            raise HTTPException(404, "No such movie")
        return found

    @app.put("/api/movies/{number}/place")
    def movie_place(number: str, body: Place):
        """Where a movie was left. Past the end credits it counts as watched, so it leaves Continue watching."""
        known_shape(number, 12, "movie")
        library.started(number)
        store.save_movie_place(number, body.position, body.length)
        return {"ok": True}

    def add_to_library(kind, number, what):
        known_shape(number, 12, what)
        try:
            add(sources["manager"].address(), kind.kind, number)
        except urllib.error.HTTPError as exc:
            raise HTTPException(404 if exc.code == 404 else 502, f"IPTV Manager could not add the {what}")
        except Exception as exc:
            logger.warning("Adding to %s failed: %s", kind.kind, type(exc).__name__)
            raise HTTPException(502, "IPTV Manager did not answer")
        kind.look_again()
        return {"ok": True}

    @app.put("/api/movies/{number}/picked")
    def add_movie(number: str):
        return add_to_library(library, number, "movie")

    @app.put("/api/series/{number}/picked")
    def add_series(number: str):
        return add_to_library(shows, number, "series")

    @app.get("/api/streaming")
    def streaming_rows():
        """What is popular and new on each streaming service. No rows without a TMDB key."""
        return streaming.list(library, shows, sources["manager"].address())

    @app.get("/api/series")
    def series_rows():
        return shows.list(sources["manager"].address())

    @app.get("/api/series/{number}")
    def one_series(number: str):
        found = shows.one(sources["manager"].address(), number)
        if not found:
            raise HTTPException(404, "No such series")
        return found

    @app.put("/api/series/{number}/episodes/{episode}/place")
    def episode_place(number: str, episode: str, body: Place):
        known_shape(number, 12, "series")
        known_shape(episode, 15, "episode")
        shows.started(number)
        store.save_episode_place(number, episode, body.position, body.length, STARTED_SECONDS, FINISHED_PART)
        return {"ok": True}

    @app.put("/api/series/{number}/episodes/{episode}/watched")
    def episode_watched(number: str, episode: str, body: Watched):
        known_shape(number, 12, "series")
        known_shape(episode, 15, "episode")
        shows.started(number)
        store.mark_episode(number, episode, body.watched)
        return {"ok": True}

    @app.get("/api/settings")
    def settings():
        return store.settings()

    @app.put("/api/settings")
    def save_settings(body: Settings):
        saved = checked(store.save_settings, body.changes)
        if "language" in body.changes:
            wake.set()          # make the streaming rows again now
        return saved

    @app.post("/api/settings/reset")
    def reset(body: Reset):
        if not body.confirm:
            raise HTTPException(422, "confirm must be true")
        return store.reset_settings()

    @app.get("/api/channels")
    def channels():
        rows, fresh = lineup()
        return {"channels": store.merge(rows), "manager_ok": fresh}

    @app.get("/api/antenna")
    def antenna_channels():
        rows, fresh = stations()
        return {"channels": rows, "ok": fresh}

    @app.put("/api/channels/order")
    def order(body: Order):
        store.save_order(body.numbers, body.antenna)
        return {"ok": True}

    @app.put("/api/channels/{number}")
    def channel(number: str, body: ChannelChange):
        changes = body.model_dump(exclude_unset=True)
        if changes.get("shown", True) is None:
            raise HTTPException(422, "shown must be true or false")
        if len(number) > 20:
            raise HTTPException(422, "channel number is too long")
        checked(store.save_channel, number, changes)
        return {"ok": True}

    @app.post("/api/sessions")
    def session(body: Session):
        if body.preset not in PRESETS:
            raise HTTPException(422, "preset must be FAST, BALANCED or SMOOTH")
        store.save_session(body.model_dump())
        return {"ok": True}

    @app.get("/api/history")
    def history():
        return store.history()

    return app


def from_env():
    """The real app, started by uvicorn --factory. Tests build their own on a temp folder."""
    return create_app(os.path.join(HERE, "data"), os.environ.get("IPTV_MANAGER_URL", ""), watch=WATCH_SECONDS,
                      tmdb_key=os.environ.get("TMDB_KEY", "").strip())
