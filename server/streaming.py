"""What is popular and new on the streaming services, from TMDB, as far as the provider has it."""

import json
import logging
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import date, timedelta
from itertools import chain, zip_longest

from movies import MAX_BYTES
from series import last_nightly

logger = logging.getLogger("uvicorn.error")
TMDB = "https://api.themoviedb.org/3"
PICTURES = "https://image.tmdb.org/t/p"
CREDIT = "This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming data from JustWatch."
SERVICES = (                    # the name IPTV Manager knows it by, the name to show, TMDB's US provider numbers
    ("netflix", "Netflix", "8|1796"),
    ("prime", "Prime Video", "9|2100"),
    ("apple", "Apple TV", "350"),
    ("disney", "Disney+", "337"),
    ("hulu", "Hulu", "15"),
    ("max", "HBO Max", "1899"),
)
KINDS = {"movie": ("movie", "primary_release_date"), "series": ("tv", "first_air_date")}
LISTS = ("Popular", "New")
PAGES = (1, 2)                  # 20 titles each. IPTV Manager takes at most 1000 titles in one go
ROW_TITLES = 20
NEW_DAYS = 400
NEW_VOTES = 15                  # leaves out titles nobody has heard of
NEWS_AND_TALK = "10763|10767"
RETRY_SECONDS = 3600
FIND_TIMEOUT_SECONDS = 180      # right after a restart, IPTV Manager first reads the whole catalog


def fetch_tmdb(key, path, query):
    """The address holds the key, so never log it."""
    url = f"{TMDB}/{path}?{urllib.parse.urlencode({**query, 'api_key': key})}"
    with urllib.request.urlopen(url, timeout=20) as response:
        return json.loads(response.read(MAX_BYTES))


def find_titles(base, titles, language):
    """IPTV Manager's copy of each title in one language, or None, in the same order."""
    request = urllib.request.Request(
        f"{base}/api/tv/find", json.dumps({"titles": titles, "language": language}).encode(), {"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=FIND_TIMEOUT_SECONDS) as response:
        return json.loads(response.read(MAX_BYTES))["found"]


def discover(kind, providers, new, page, today, language="en"):
    """The TMDB question for one page of one list: titles that come with the subscription.

    English means made in English. For other languages it is any title, by its name there, as the provider
    has few titles made in them and many dubbed ones.
    """
    path, released = KINDS[kind]
    query = {
        "watch_region": "US", "with_watch_providers": providers, "with_watch_monetization_types": "flatrate|ads",
        "include_adult": "false", "page": page, "sort_by": "popularity.desc",
    }
    query |= {"with_original_language": "en"} if language == "en" else {"language": language}
    if kind == "series":
        query["without_genres"] = NEWS_AND_TALK
    if new:
        query |= {
            "sort_by": f"{released}.desc", f"{released}.lte": today, f"{released}.gte": today - timedelta(days=NEW_DAYS),
            "vote_count.gte": NEW_VOTES,
        }
    return f"discover/{path}", query


def picture(path, size):
    return f"{PICTURES}/{size}{path}" if isinstance(path, str) and re.fullmatch(r"/[\w.-]+", path) else ""


def title_of(kind, item, genres):
    released = item.get("release_date") or item.get("first_air_date") or ""
    score = item.get("vote_average") or 0
    return {
        "kind": kind,
        "title": item.get("title") or item.get("name") or "",
        "year": released[:4],
        "released": released,
        "countries": item.get("origin_country") or [],
        "plot": item.get("overview") or "",
        "genres": [genres[g] for g in item.get("genre_ids") or [] if g in genres],
        "rating": f"{score:.1f}" if score else "",
        "poster": picture(item.get("poster_path"), "w342"),
        "backdrop": picture(item.get("backdrop_path"), "w1280"),
    }


def alternate(*lists):
    return [title for title in chain(*zip_longest(*lists)) if title]


def one_row(titles):
    """The first titles of a row, each once."""
    once = {}
    for title in titles:
        once.setdefault((title["kind"], title["id"]), title)
    return list(once.values())[:ROW_TITLES]


def with_library(titles, library, shows, base):
    """Titles with what the library knows about each one: its details, its place, and whether it is picked."""
    mine, known = {}, {}
    for kind, of in (("movie", library), ("series", shows)):
        mine[kind] = {row["id"] for row in of.picked(base)[0] if row.get("picked", True)}
        known[kind] = {row["id"]: row for row in of.list(base)[of.kind]}
    blank = {
        "movie": {"seconds": 0, "position": 0, "watched": 0},
        "series": {"seasons": 0, "episode_count": 0, "next": None, "watched": 0},
    }
    return [
        {**blank[title["kind"]], **title,
         **{k: v for k, v in known[title["kind"]].get(title["id"], {}).items() if v},
         "picked": title["id"] in mine[title["kind"]]}
        for title in titles
    ]


class Streaming:
    """The rows for the home screen, made once a day and after a refresh in IPTV Manager."""

    def __init__(self, store, key, tmdb=fetch_tmdb, find=find_titles):
        self.store, self.key, self.tmdb, self.find = store, key, tmdb, find
        self.lock = threading.Lock()
        self.retry, self.tried = 0, ""

    def saved(self):
        return {"at": 0, "language": "en", "rows": [], **(self.store.cache_get("streaming") or {})}

    def title(self, kind, number):
        """One title from the rows, or None."""
        titles = (title for row in self.saved()["rows"] for title in row["titles"])
        return next((title for title in titles if title["kind"] == kind and title["id"] == number), None)

    def refresh(self, base, refreshed=0):
        """Make the rows again if it is time to. The old ones stay until every question is answered."""
        now = time.time()
        with self.lock:
            due = max(last_nightly(now), refreshed if refreshed <= now else 0)
            language, saved = self.store.settings()["language"], self.saved()
            if not (self.key and base) or (now < self.retry and language == self.tried):
                return
            if saved["at"] >= due and saved["language"] == language:
                return
            self.retry, self.tried = now + RETRY_SECONDS, language
            try:
                rows = self._rows(base, language)
            except urllib.error.HTTPError as exc:
                logger.warning("Streaming rows failed: HTTP %s", exc.code)
                return
            except Exception as exc:
                logger.warning("Streaming rows failed: %s", type(exc).__name__)
                return
            self.store.cache_put("streaming", {"at": now, "language": language, "rows": rows})
            self.retry = 0
            logger.info("Streaming rows: %s", ", ".join(f"{row['name']} {len(row['titles'])}" for row in rows))

    def _rows(self, base, language):
        today = date.today()
        genres = {
            kind: {g["id"]: g["name"] for g in self.tmdb(self.key, f"genre/{path}/list", {"language": language})["genres"]}
            for kind, (path, _) in KINDS.items()
        }
        lists = {}
        for service, _, providers in SERVICES:
            for name in LISTS:
                for kind in KINDS:
                    items = []
                    for page in PAGES:
                        question = discover(kind, providers, name == "New", page, today, language)
                        items += self.tmdb(self.key, *question)["results"]
                    titles = [title_of(kind, item, genres[kind]) for item in items]
                    lists[service, name, kind] = [title for title in titles if title["title"]]
        wanted = [
            {"kind": title["kind"], "title": title["title"], "year": int(title["year"]) if title["year"] else None,
             "service": service, "countries": title["countries"]}
            for (service, _, _), titles in lists.items() for title in titles
        ]
        found = iter(self.find(base, wanted, language))
        for key, titles in lists.items():
            matched = [(title, next(found)) for title in titles]
            lists[key] = [
                {**title, "id": copy["id"], "is_4k": copy["is_4k"], "id_4k": copy["id_4k"] or "", "added": ""}
                for title, copy in matched if copy
            ]
        rows = []
        for service, shown, _ in SERVICES:
            popular, new = ([lists[service, name, kind] for kind in KINDS] for name in LISTS)
            newest = sorted(chain(*new), key=lambda title: title["released"], reverse=True)
            rows.append({"name": f"Popular on {shown}", "titles": one_row(alternate(*popular))})
            rows.append({"name": f"New on {shown}", "titles": one_row(newest)})
        return [row for row in rows if row["titles"]]

    def list(self, library, shows, base):
        """The rows, with what the library knows about each title."""
        rows = self.saved()["rows"]
        known = with_library([title for row in rows for title in row["titles"]], library, shows, base)
        titles = iter(known)
        return {
            "rows": [{"name": row["name"], "titles": [next(titles) for _ in row["titles"]]} for row in rows],
            "credit": CREDIT if rows else "",
            "loading": bool(self.key) and not rows,
        }
