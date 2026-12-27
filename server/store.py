"""Settings, channel choices and viewing history for the TV app, in one SQLite file."""

import json
import os
import re
import sqlite3
import time
from contextlib import contextmanager
from urllib.parse import urlsplit

PRESETS = ("FAST", "BALANCED", "SMOOTH")
ANTENNA = "ant:"            # antenna channels are saved as "ant:8.1", so they never mix with IPTV numbers
NO_NETWORK = "none"
STATION_NETWORKS = ("Fox", "CBS", "NBC", "ABC")
HISTORY_DAYS = 90
DETAILS_TABLES = {"movies": "movie_details", "series": "series_details"}

with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "sports.json"), encoding="utf-8") as _file:
    SPORTS = json.load(_file)   # {"nfl": {"name": "NFL", "teams": {"PIT": "Pittsburgh Steelers"}}}

# The name IPTV Manager knows it by, the name to show, TMDB's US provider numbers.
SERVICES = (
    ("netflix", "Netflix", "8|1796"),
    ("prime", "Prime Video", "9|2100"),
    ("apple", "Apple TV", "350"),
    ("disney", "Disney+", "337"),
    ("hulu", "Hulu", "15"),
    ("max", "HBO Max", "1899"),
)

LANGUAGES = {                   # the ones IPTV Manager can search the provider for
    "en": "English", "es": "Spanish", "fr": "French", "de": "German", "it": "Italian",
    "pt": "Portuguese", "nl": "Dutch", "pl": "Polish", "tr": "Turkish",
}
DEFAULTS = {
    "language": "en",           # of the streaming rows, the sound and the subtitles
    "default_preset": "BALANCED",
    "fast_seconds": 3,
    "balanced_seconds": 15,
    "smooth_seconds": 30,
    "quick_start": True,        # Fast and Balanced start early, then play slightly slow until the cushion fills
    "quick_start_seconds": 3,
    "catch_up_speed": 0.95,
    "retry_seconds": 1,         # first wait before reconnecting; the app backs off from here
    "teams": {sport: [] for sport in SPORTS},
    "hidden_services": [],      # streaming services left off the home screen, so a new one starts as shown
}

_INTS = {
    "fast_seconds": (1, 60), "balanced_seconds": (1, 60), "smooth_seconds": (1, 60),
    "quick_start_seconds": (1, 30), "retry_seconds": (1, 30),
}


THIS_MACHINE = ("localhost", "0.0.0.0", "::1", "host.docker.internal")


def check_address(raw):
    """Return "http://host:port", else raise ValueError. The TV uses this address too."""
    text = raw.strip()
    if "://" not in text:
        text = "http://" + text
    try:
        url = urlsplit(text)
        host, port = url.hostname, url.port
    except ValueError:
        host = None
    if not host or url.scheme not in ("http", "https") or re.search(r"[^\w.:\[\]-]", url.netloc.split("@")[-1]):
        raise ValueError("Enter an address like http://192.168.1.10:5102")
    if "@" in url.netloc:
        raise ValueError("Leave out the user name and password")
    if url.path.strip("/") or url.query or url.fragment:
        raise ValueError("Enter only the address, with nothing after the port number")
    if host in THIS_MACHINE or host.startswith("127."):
        raise ValueError("The TV can\u2019t reach that address. Use the server\u2019s address on your network")
    return f"{url.scheme}://{url.netloc.lower()}"


def check(key, value):
    """Return the value if the setting accepts it, else raise ValueError."""
    if key not in DEFAULTS:
        raise ValueError(f"Unknown setting: {key}")
    if key == "default_preset":
        if value not in PRESETS:
            raise ValueError("default_preset must be FAST, BALANCED or SMOOTH")
        return value
    if key == "language":
        if not isinstance(value, str) or value not in LANGUAGES:
            raise ValueError("language must be one of " + ", ".join(LANGUAGES))
        return value
    if key == "quick_start":
        if not isinstance(value, bool):
            raise ValueError("quick_start must be true or false")
        return value
    if key == "teams":
        if not isinstance(value, dict):
            raise ValueError("teams must list team codes by sport")
        clean = {sport: [] for sport in SPORTS}
        for sport, codes in value.items():
            if sport not in SPORTS or not isinstance(codes, list):
                raise ValueError(f"Unknown sport: {sport}")
            for code in codes:
                if not isinstance(code, str) or code not in SPORTS[sport]["teams"]:
                    raise ValueError(f"Unknown team: {code}")
            clean[sport] = list(dict.fromkeys(codes))
        return clean
    if key == "hidden_services":
        known = [service for service, _, _ in SERVICES]
        if not isinstance(value, list) or any(service not in known for service in value):
            raise ValueError("hidden_services must be some of " + ", ".join(known))
        return [service for service in known if service in value]
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError(f"{key} must be a number")
    if key == "catch_up_speed":
        if not 0.90 <= value <= 0.99:
            raise ValueError("catch_up_speed must be from 0.90 to 0.99")
        return round(float(value), 2)
    low, high = _INTS[key]
    if value != int(value) or not low <= value <= high:
        raise ValueError(f"{key} must be a whole number from {low} to {high}")
    return int(value)


class Store:
    def __init__(self, path):
        self.path = path
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        with self._db() as con:
            con.executescript(
                """
                CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS channels (
                    number TEXT PRIMARY KEY,
                    shown INTEGER NOT NULL DEFAULT 1,
                    preset TEXT,
                    position INTEGER,
                    network TEXT,
                    favorite INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS sessions (
                    id TEXT PRIMARY KEY,
                    started REAL NOT NULL,
                    number TEXT NOT NULL,
                    name TEXT NOT NULL,
                    preset TEXT NOT NULL,
                    watched REAL NOT NULL,
                    stops INTEGER NOT NULL,
                    stopped REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS cache (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS movie_details (id TEXT PRIMARY KEY, at REAL NOT NULL, ok INTEGER NOT NULL, value TEXT);
                CREATE TABLE IF NOT EXISTS movie_places (
                    id TEXT PRIMARY KEY,
                    position REAL NOT NULL,
                    length REAL NOT NULL,
                    updated REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS series_details (id TEXT PRIMARY KEY, at REAL NOT NULL, ok INTEGER NOT NULL, value TEXT);
                CREATE TABLE IF NOT EXISTS episode_places (
                    id TEXT PRIMARY KEY,
                    series TEXT NOT NULL,
                    position REAL NOT NULL,
                    length REAL NOT NULL,
                    updated REAL NOT NULL,
                    watched INTEGER NOT NULL
                );
                """
            )
            columns = [r["name"] for r in con.execute("PRAGMA table_info(channels)")]
            if "network" not in columns:
                con.execute("ALTER TABLE channels ADD COLUMN network TEXT")   # made before 0.3
            if "favorite" not in columns:
                con.execute("ALTER TABLE channels ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0")   # made before 0.7

    @contextmanager
    def _db(self):
        con = sqlite3.connect(self.path, timeout=5)
        con.row_factory = sqlite3.Row
        try:
            with con:
                yield con
        finally:
            con.close()

    def settings(self):
        out = json.loads(json.dumps(DEFAULTS))
        with self._db() as con:
            for row in con.execute("SELECT key, value FROM settings"):
                try:
                    out[row["key"]] = check(row["key"], json.loads(row["value"]))
                except ValueError:
                    pass  # left over from another version: keep the default
        return out

    def save_settings(self, changes):
        clean = {k: check(k, v) for k, v in changes.items()}  # all or nothing
        with self._db() as con:
            con.executemany(
                "INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)",
                [(k, json.dumps(v)) for k, v in clean.items()],
            )
        return self.settings()

    def reset_settings(self):
        """Back to normal playback. The language, sources, teams, streaming services, channels and history stay."""
        with self._db() as con:
            con.execute("DELETE FROM settings WHERE key NOT IN ('language', 'teams', 'hidden_services', 'manager_url', 'antenna_url')")
        return self.settings()

    def address(self, kind):
        """The "manager" or "antenna" address saved on the page, or None.

        Kept out of settings() because saving one needs a test.
        """
        with self._db() as con:
            row = con.execute("SELECT value FROM settings WHERE key = ?", (kind + "_url",)).fetchone()
        return json.loads(row["value"]) if row else None

    def save_address(self, kind, address):
        with self._db() as con:
            con.execute("INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)", (kind + "_url", json.dumps(address)))

    def channel_choices(self):
        with self._db() as con:
            return {
                r["number"]: {"shown": bool(r["shown"]), "preset": r["preset"], "position": r["position"], "network": r["network"],
                              "favorite": bool(r["favorite"])}
                for r in con.execute("SELECT * FROM channels")
            }

    def save_channel(self, number, changes):
        if "preset" in changes and changes["preset"] is not None and changes["preset"] not in PRESETS:
            raise ValueError("preset must be FAST, BALANCED, SMOOTH or empty")
        if changes.get("network") not in (None, NO_NETWORK, *STATION_NETWORKS):
            raise ValueError("network must be Fox, CBS, NBC, ABC, none or empty")
        with self._db() as con:
            con.execute("INSERT OR IGNORE INTO channels (number) VALUES (?)", (number,))
            if "shown" in changes:
                con.execute("UPDATE channels SET shown = ? WHERE number = ?", (int(changes["shown"]), number))
            if "preset" in changes:
                con.execute("UPDATE channels SET preset = ? WHERE number = ?", (changes["preset"], number))
            if "network" in changes:
                con.execute("UPDATE channels SET network = ? WHERE number = ?", (changes["network"], number))
            if "favorite" in changes:
                con.execute("UPDATE channels SET favorite = ? WHERE number = ?", (int(bool(changes["favorite"])), number))

    def save_order(self, numbers, antenna=False):
        """Listed channels come first, in this order. The rest follow by number."""
        with self._db() as con:
            con.execute("UPDATE channels SET position = NULL WHERE (number LIKE ?) = ?", (ANTENNA + "%", int(antenna)))
            for position, number in enumerate(dict.fromkeys(numbers)):
                con.execute("INSERT OR IGNORE INTO channels (number) VALUES (?)", (number,))
                con.execute("UPDATE channels SET position = ? WHERE number = ?", (position, number))

    def merge(self, lineup):
        """Lineup rows with the saved choices applied, in display order."""
        choices = self.channel_choices()
        blank = {"shown": True, "preset": None, "position": None, "network": None, "favorite": False}
        rows = [{**c, **choices.get(c.get("key", c["number"]), blank)} for c in lineup]

        def order(row):
            try:
                number = float(row["number"])
            except ValueError:
                number = float("inf")
            return (row["position"] is None, row["position"] or 0, number)

        rows.sort(key=order)
        return rows

    def save_session(self, s):
        with self._db() as con:
            con.execute(
                """INSERT INTO sessions (id, started, number, name, preset, watched, stops, stopped)
                   VALUES (:id, :started, :number, :name, :preset, :watched, :stops, :stopped)
                   ON CONFLICT(id) DO UPDATE SET preset = excluded.preset, watched = excluded.watched,
                     stops = excluded.stops, stopped = excluded.stopped""",
                {**s, "started": time.time() - s["watched"]},
            )
            con.execute("DELETE FROM sessions WHERE started < ?", (time.time() - HISTORY_DAYS * 86400,))

    def history(self):
        """Per channel, most stops per hour first."""
        with self._db() as con:
            rows = con.execute(
                """SELECT number, name, COUNT(*) AS sessions, SUM(watched) AS watched,
                          SUM(stops) AS stops, SUM(stopped) AS stopped, MAX(started) AS last
                   FROM sessions GROUP BY number, name"""
            ).fetchall()
        out = [dict(r) for r in rows]
        for r in out:
            r["stops_per_hour"] = round(r["stops"] * 3600 / r["watched"], 1) if r["watched"] else 0
        out.sort(key=lambda r: (-r["stops_per_hour"], -r["last"]))
        return out

    def cache_get(self, key):
        with self._db() as con:
            row = con.execute("SELECT value FROM cache WHERE key = ?", (key,)).fetchone()
        return json.loads(row["value"]) if row else None

    def cache_put(self, key, value):
        with self._db() as con:
            con.execute("INSERT OR REPLACE INTO cache (key, value) VALUES (?, ?)", (key, json.dumps(value)))

    def details(self, kind):
        with self._db() as con:
            return {
                r["id"]: {"at": r["at"], "ok": bool(r["ok"]), "details": json.loads(r["value"]) if r["value"] else None}
                for r in con.execute(f"SELECT * FROM {DETAILS_TABLES[kind]}")
            }

    def save_details(self, kind, number, details):
        """None means the provider had none. Any details saved earlier stay."""
        with self._db() as con:
            con.execute(
                f"""INSERT INTO {DETAILS_TABLES[kind]} (id, at, ok, value) VALUES (?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET at = excluded.at, ok = excluded.ok, value = COALESCE(excluded.value, value)""",
                (number, time.time(), int(details is not None), None if details is None else json.dumps(details)),
            )

    def movie_places(self):
        with self._db() as con:
            return {r["id"]: dict(r) for r in con.execute("SELECT * FROM movie_places")}

    def save_movie_place(self, number, position, length):
        with self._db() as con:
            con.execute("INSERT OR REPLACE INTO movie_places VALUES (?, ?, ?, ?)", (number, position, length, time.time()))

    def episode_places(self, series=None):
        """Episodes that were played or marked, by id."""
        with self._db() as con:
            rows = con.execute("SELECT * FROM episode_places WHERE ? IS NULL OR series = ?", (series, series))
            return {r["id"]: {**dict(r), "watched": bool(r["watched"])} for r in rows}

    def save_episode_place(self, series, episode, position, length, started, finished):
        """Where an episode was left.

        A first look shorter than `started` seconds isn't kept. Once an episode counts as watched it
        stays watched, so playing it again doesn't lose the mark.
        """
        with self._db() as con:
            if position < started:
                con.execute("UPDATE episode_places SET position = ?, length = ? WHERE id = ?", (position, length, episode))
                return
            con.execute(
                """INSERT INTO episode_places (id, series, position, length, updated, watched) VALUES (?, ?, ?, ?, ?, ?)
                   ON CONFLICT(id) DO UPDATE SET position = excluded.position, length = excluded.length,
                     updated = excluded.updated, watched = MAX(watched, excluded.watched)""",
                (episode, series, position, length, time.time(), int(position >= length * finished)),
            )

    def mark_episode(self, series, episode, watched):
        with self._db() as con:
            con.execute("DELETE FROM episode_places WHERE id = ?", (episode,))
            if watched:
                con.execute("INSERT INTO episode_places VALUES (?, ?, 0, 0, ?, 1)", (episode, series, time.time()))
