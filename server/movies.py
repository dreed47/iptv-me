"""Movies picked in IPTV Manager, with their details and where each one was left off."""

import json
import logging
import re
import threading
import time
import urllib.error
import urllib.request

from inside import reach

logger = logging.getLogger("uvicorn.error")
LIST_FRESH_SECONDS = 60
DETAILS_FRESH_SECONDS = 30 * 86400
DETAILS_RETRY_SECONDS = 3600
WATCH_SECONDS = 300             # how often to look for a refresh while no TV is asking
DETAILS_PAUSE_SECONDS = 0.5     # one movie at a time, so the provider isn't hammered on the first run
MAX_BYTES = 2_000_000
STARTED_SECONDS = 60            # opened by mistake: don't offer to resume
FINISHED_PART = 0.95            # the credits
DETAILS = ("plot", "genres", "seconds", "rating", "poster", "backdrop")
SAME_GENRE = {
    "sci-fi": "Science Fiction", "sci fi": "Science Fiction", "science-fiction": "Science Fiction",
    "sport": "Sports", "musical": "Music", "biography": "History", "kids": "Family",
    "tv movie": "TV Movie",
}


def _read(url):
    with urllib.request.urlopen(reach(url), timeout=25) as response:
        return json.loads(response.read(MAX_BYTES))


def fetch_movies(base):
    return _read(f"{base}/api/tv/movies")


def fetch_movie(base, number):
    return _read(f"{base}/api/tv/movies/{number}")


def pick_title(base, kind, number, on):
    """Pick a title in IPTV Manager, or take it off the picks. kind is "movies" or "series"."""
    request = urllib.request.Request(reach(f"{base}/api/tv/{kind}/{number}/picked"), method="PUT" if on else "DELETE")
    with urllib.request.urlopen(request, timeout=60) as response:
        response.read(MAX_BYTES)


def tidy_genres(genres):
    names = [SAME_GENRE.get(g.strip().lower(), g.strip().title()) for g in genres if g.strip()]
    return list(dict.fromkeys(names))


def tidy_title(title, year):
    """Clean names such as "100.The.Apartment.1960" and "21. It's a Wonderful Life" from ranked lists,
    and drop what the provider adds, as in "The Pitt (US)" and "4K-A+ - Stick"."""
    name = re.sub(r"^(?:4K|UHD)(?:[^\s\w]\S*)? - (?=\S)", "", title)
    name = re.sub(r"^\d{1,3}\.\s*(?=[^\W\d])", "", name)
    name = re.sub(r"\s+\([A-Z]{2}\)$", "", name)
    if " " not in name and name.count(".") >= 2:
        name = name.replace(".", " ").strip()
        found = re.fullmatch(r"(.+) ((?:19|20)\d\d)", name)
        if found and (not year or str(year) == found[2]):
            name, year = found[1], found[2]
    return name or title, year


def tidy_seconds(seconds):
    """Some movies come with their length in minutes. No movie is under 5 minutes long."""
    return seconds * 60 if 0 < seconds < 300 else seconds


def one_copy_each(rows):
    """Leave out a 4K copy when a regular copy of the same film is picked too, unless it is on the watchlist.

    The 4K files are several times bigger, and some arrive slower than they play.
    """
    regular = {
        (row["title"].lower(), str(row["year"]))
        for row in rows if row["year"] and not row["is_4k"] and row.get("picked", True)
    }
    return [row for row in rows if row.get("listed") or not (row["is_4k"] and (row["title"].lower(), str(row["year"])) in regular)]


def in_progress(place):
    return bool(place) and place["position"] >= STARTED_SECONDS and place["position"] < place["length"] * FINISHED_PART


class Library:
    """What is picked in IPTV Manager, with the details saved so far. Movies and Series build on this.

    Titles that were started or put on a watchlist without being picked are extras. They come along with
    "picked" set to False, so they show up in Continue watching and on the watchlist.
    """

    kind = ""           # names the saved list and details
    keep = ()           # the details worth saving
    fresh = DETAILS_FRESH_SECONDS

    def __init__(self, store, fetch, fetch_one, pause=DETAILS_PAUSE_SECONDS, elsewhere=lambda number: None):
        self.store, self.fetch, self.fetch_one, self.pause = store, fetch, fetch_one, pause
        self.elsewhere = elsewhere      # finds a title that isn't picked by its number
        self.lock = threading.Lock()
        self.at, self.base, self.ok = None, None, False
        self.worker = None
        self.refreshed = 0      # when Refresh was last pressed in IPTV Manager

    def picked(self, base):
        """The picked rows, their saved details by id, and whether details are still loading in the background."""
        with self.lock:
            if base and (base != self.base or self.at is None or time.monotonic() - self.at > LIST_FRESH_SECONDS):
                self.at, self.base = time.monotonic(), base
                try:
                    reply = self.fetch(base)
                    self._keep_dropped(reply[self.kind])
                    self.store.cache_put(self.kind, reply[self.kind])
                    self.refreshed = reply.get("refreshed") or 0        # an older IPTV Manager doesn't send it
                    self.ok = True
                except Exception as exc:
                    self.ok = False
                    logger.warning("The %s list failed: %s", self.kind, type(exc).__name__)
            picked = self.store.cache_get(self.kind) or []
            numbers = {row["id"] for row in picked}
            picked += [row for number, row in self._extras().items() if number not in numbers]
            details = self.store.details(self.kind)
            due = [row["id"] for row in picked if self._due(details.get(row["id"]))]
            if base and self.ok and due and not (self.worker and self.worker.is_alive()):
                self.worker = threading.Thread(target=self._load, args=(base, due), daemon=True)
                self.worker.start()
            loading = bool(self.worker and self.worker.is_alive())
        return picked, {number: saved["details"] or {} for number, saved in details.items()}, loading

    def _extras(self):
        return self.store.cache_get(f"extras.{self.kind}") or {}

    def _keep_dropped(self, rows):
        """A title that is no longer picked stays an extra while somebody has it on a watchlist or has started it."""
        numbers = {row["id"] for row in rows}
        gone = {row["id"]: row for row in self.store.cache_get(self.kind) or [] if row["id"] not in numbers}
        kept = gone.keys() & self.store.in_use(self.kind) if gone else ()
        if kept:
            self.store.cache_put(f"extras.{self.kind}", {**self._extras(), **{n: {**gone[n], "picked": False} for n in kept}})

    def remember(self, number):
        """Keep a title that isn't picked, because the rows it came from change every day. False when it is unknown."""
        with self.lock:
            extras = self._extras()
            if number in extras or any(row["id"] == number for row in self.store.cache_get(self.kind) or []):
                return True
            title = self.elsewhere(number)
            if title:
                self.store.cache_put(f"extras.{self.kind}", {**extras, number: {**title, "picked": False}})
            return bool(title)

    def look_again(self):
        """Read the list again the next time someone asks, because it just changed."""
        with self.lock:
            self.at = None

    def _due(self, saved):
        if not saved:
            return True
        now = time.time()
        if now - saved["at"] > (self.fresh if saved["ok"] else DETAILS_RETRY_SECONDS):
            return True
        return saved["at"] < self._outdated(now, saved["ok"])

    def _outdated(self, now, ok):
        """Details saved before this time are asked for again. A film doesn't change, so only failed ones are."""
        return 0 if ok else self._refreshed(now)

    def _refreshed(self, now):
        return self.refreshed if self.refreshed <= now else 0       # a clock that is ahead must not ask forever

    def _load(self, base, numbers):
        for number in numbers:
            if not self.load_one(base, number):
                return
            time.sleep(self.pause)

    def load_one(self, base, number):
        """Ask for one title's details and save them. False means IPTV Manager is away, so try later."""
        try:
            reply = self.fetch_one(base, number)
            details = {k: reply[k] for k in self.keep if k in reply}
            details["genres"] = tidy_genres(details.get("genres") or [])
            self._compare(details, (self.store.details(self.kind, number).get(number) or {}).get("details") or {})
            self.store.save_details(self.kind, number, details)
        except urllib.error.HTTPError as exc:
            logger.warning("Details for %s %s failed: HTTP %s", self.kind, number, exc.code)
            self.store.save_details(self.kind, number, None)
        except Exception as exc:
            logger.warning("Details for %s stopped: %s", self.kind, type(exc).__name__)
            return False
        return True

    def _compare(self, details, before):
        """A chance to note what changed since the details were saved before."""

    def _find(self, base, number, needed=""):
        """A title and its details, picked or not. Asks for the details now if they, or the needed one, aren't saved."""
        picked, details, _ = self.picked(base)
        found = next((row for row in picked if row["id"] == number), None)
        if not found:
            found = self.elsewhere(number)
            if not found:
                return None, {}
            found = {**found, "picked": False}
        saved = details.get(number) or {}
        if base and not (saved.get(needed) if needed else saved) and self.load_one(base, number):
            saved = self.store.details(self.kind)[number]["details"] or {}
        return found, saved


class Movies(Library):
    kind = "movies"
    keep = DETAILS

    @staticmethod
    def _row(movie, saved, place, listed, away):
        title, year = tidy_title(movie["title"], movie.get("year"))
        return {
            "plot": "", "genres": [], "rating": "", "poster": "", "backdrop": "", "picked": True,
            **movie, "title": title, "year": year,
            **{k: v for k, v in saved.items() if v},
            "seconds": tidy_seconds(saved.get("seconds") or 0),
            "position": round(place["position"]) if in_progress(place) else 0,
            "watched": place["updated"] if in_progress(place) and place["updated"] > away else 0,     # when, for Continue watching
            "listed": listed,
        }

    def list(self, base, person):
        """The picked movies with whatever details are saved so far. Missing details load in the background."""
        picked, details, loading = self.picked(base)
        places = self.store.movie_places(person)
        listed, away = self.store.watchlist(person, self.kind), self.store.put_away(person, self.kind)
        rows = [
            self._row(movie, details.get(movie["id"]) or {}, places.get(movie["id"]), listed.get(movie["id"], 0), away.get(movie["id"], 0))
            for movie in picked
        ]
        rows = one_copy_each(rows)
        rows.sort(key=lambda row: row["title"].lower())     # tidying can change the order
        return {"movies": rows, "ok": self.ok, "loading": loading}

    def one(self, base, number, person):
        """One movie, or None. Asks for its details now if they aren't saved yet."""
        found, saved = self._find(base, number)
        if not found:
            return None
        place = self.store.movie_places(person).get(number)
        return self._row(found, saved, place, self.store.watchlist(person, self.kind).get(number, 0),
                         self.store.put_away(person, self.kind).get(number, 0))
