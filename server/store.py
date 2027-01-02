"""Settings, people, channel choices and viewing history for the TV app, in one SQLite file."""

import hashlib
import json
import os
import re
import secrets
import sqlite3
import threading
import time
from contextlib import contextmanager
from urllib.parse import urlsplit

PRESETS = ("FAST", "BALANCED", "SMOOTH")
ANTENNA = "ant:"            # antenna channels are saved as "ant:8.1", so they never mix with IPTV numbers
FEED = "feed:"              # a kids' channel, or one that a person added, straight from the provider's feed, by its number there
NO_NETWORK = "none"
MOST_PEOPLE = 12
TEXT_SIZES = ("normal", "large", "xlarge")
LONGEST_NAME = 20
CHARACTERS_FOLDER = os.path.join(os.path.dirname(os.path.abspath(__file__)), "static", "characters")
CHARACTERS = tuple(sorted(f[:-4] for f in os.listdir(CHARACTERS_FOLDER) if f.endswith(".png")))
CHARACTERS_VERSION = 1      # raise it when a drawing changes, so nobody keeps the old one
PHOTO = "photo"             # in people.picture. Anything else there is the name of a character
HELPS = ("watchlist", "streaming", "teams")      # what Home on the TV explains until it is in use or hidden
KIDS_KINDS = ("channel", "movie", "series")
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
    ("paramount", "Paramount+", "2303|2616"),
    ("peacock", "Peacock", "386|387"),
    ("pbs", "PBS", "209|2796"),
    ("hallmark", "Hallmark+", "2058|290|1746"),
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
    "screensaver": True,        # pictures from the library after five minutes without a button press
    "remote": True,             # the remote on the phone page, for anyone at home
    "kids_youtube": False,      # a button to the YouTube app, which has its own profiles, on the kids' home screen
    "beta": os.environ.get("UPDATE_BETA", "").strip().lower() == "on",      # versions that aren't official yet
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
    if key in ("quick_start", "screensaver", "remote", "kids_youtube", "beta"):
        if not isinstance(value, bool):
            raise ValueError(f"{key} must be true or false")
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


def character_address(character):
    return f"/static/characters/{character}.png?v={CHARACTERS_VERSION}"


TV_DAYS = 60                # a TV that hasn't opened the app for this long isn't in the list of versions
TVS = 20


class Store:
    def __init__(self, path):
        self.path = path
        self._choosing = threading.Lock()
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        with self._db() as con:
            con.executescript(
                """
                CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS channels (
                    number TEXT PRIMARY KEY,
                    shown INTEGER NOT NULL DEFAULT 1,
                    preset TEXT,
                    network TEXT
                );
                CREATE TABLE IF NOT EXISTS people (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    kids INTEGER NOT NULL DEFAULT 0,
                    picture TEXT,
                    text TEXT NOT NULL DEFAULT 'normal'
                );
                CREATE TABLE IF NOT EXISTS photos (person INTEGER PRIMARY KEY, image BLOB NOT NULL, version TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS favorites (
                    person INTEGER NOT NULL,
                    number TEXT NOT NULL,
                    place INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (person, number)
                );
                CREATE TABLE IF NOT EXISTS added_channels (
                    key TEXT PRIMARY KEY,
                    provider_name TEXT NOT NULL,
                    title TEXT NOT NULL,
                    tag TEXT NOT NULL,
                    image TEXT
                );
                CREATE TABLE IF NOT EXISTS hidden_helps (
                    person INTEGER NOT NULL,
                    name TEXT NOT NULL,
                    PRIMARY KEY (person, name)
                );
                CREATE TABLE IF NOT EXISTS watchlist (
                    person INTEGER NOT NULL,
                    kind TEXT NOT NULL,
                    id TEXT NOT NULL,
                    added REAL NOT NULL,
                    PRIMARY KEY (person, kind, id)
                );
                CREATE TABLE IF NOT EXISTS put_away (
                    person INTEGER NOT NULL,
                    kind TEXT NOT NULL,
                    id TEXT NOT NULL,
                    at REAL NOT NULL,
                    PRIMARY KEY (person, kind, id)
                );
                CREATE TABLE IF NOT EXISTS tv_names (
                    tv TEXT PRIMARY KEY,
                    name TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS tv_versions (
                    tv TEXT PRIMARY KEY,
                    version TEXT NOT NULL,
                    at REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS kids_choices (
                    kind TEXT NOT NULL,
                    id TEXT NOT NULL,
                    allowed INTEGER NOT NULL,
                    name TEXT,
                    PRIMARY KEY (kind, id)
                );
                CREATE TABLE IF NOT EXISTS sessions (
                    id TEXT PRIMARY KEY,
                    started REAL NOT NULL,
                    number TEXT NOT NULL,
                    name TEXT NOT NULL,
                    preset TEXT NOT NULL,
                    watched REAL NOT NULL,
                    stops INTEGER NOT NULL,
                    stopped REAL NOT NULL,
                    feed INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS cache (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS movie_details (id TEXT PRIMARY KEY, at REAL NOT NULL, ok INTEGER NOT NULL, value TEXT);
                CREATE TABLE IF NOT EXISTS series_details (id TEXT PRIMARY KEY, at REAL NOT NULL, ok INTEGER NOT NULL, value TEXT);
                """
            )
            con.execute("BEGIN IMMEDIATE")      # all of the changes to an older file, or none
            self._one_person(con)

    @staticmethod
    def _one_person(con):
        """Make sure there is somebody. What an older version saved for the whole house goes to the first person."""

        def columns(table):
            return [r["name"] for r in con.execute(f"PRAGMA table_info({table})")]

        if "picture" not in columns("people"):
            con.execute("ALTER TABLE people ADD COLUMN picture TEXT")     # made before 0.16
        if "text" not in columns("people"):
            con.execute("ALTER TABLE people ADD COLUMN text TEXT NOT NULL DEFAULT 'normal'")     # made before 0.24
        if "image" not in columns("added_channels"):
            con.execute("ALTER TABLE added_channels ADD COLUMN image TEXT")     # made before 0.37
        if "feed" not in columns("sessions"):
            con.execute("ALTER TABLE sessions ADD COLUMN feed INTEGER NOT NULL DEFAULT 0")     # made before 0.56
        if not con.execute("SELECT 1 FROM people").fetchone():
            con.execute("INSERT INTO people (name) VALUES ('Me')")
        first = con.execute("SELECT MIN(id) FROM people WHERE NOT kids").fetchone()[0]
        saved = columns("channels")
        if "network" not in saved:
            con.execute("ALTER TABLE channels ADD COLUMN network TEXT")   # made before 0.3
        if "forgotten" not in saved:
            con.execute("ALTER TABLE channels ADD COLUMN forgotten REAL")   # made before 0.56
        unordered = "place" not in columns("favorites")                    # made before 0.17
        if unordered:
            con.execute("ALTER TABLE favorites ADD COLUMN place INTEGER NOT NULL DEFAULT 0")
        if "favorite" in saved:                                           # made before 0.12
            unordered = True
            con.execute("INSERT OR IGNORE INTO favorites (person, number) SELECT ?, number FROM channels WHERE favorite", (first,))
            con.execute("ALTER TABLE channels DROP COLUMN favorite")
        if unordered:                                                     # the order they used to show in
            rows = con.execute(
                """SELECT person, number FROM favorites
                   ORDER BY number NOT LIKE 'ant:%', CAST(REPLACE(number, 'ant:', '') AS REAL), number"""
            ).fetchall()
            con.executemany("UPDATE favorites SET place = ? WHERE person = ? AND number = ?",
                            [(place, r["person"], r["number"]) for place, r in enumerate(rows, 1)])
        if "position" in saved:                                           # pinned channels, made before 0.13
            con.execute("ALTER TABLE channels DROP COLUMN position")
        for table, more in (("movie_places", ""), ("episode_places", "series TEXT NOT NULL,")):
            old = columns(table)
            if "person" in old:
                continue
            if old:
                con.execute(f"ALTER TABLE {table} RENAME TO old_{table}")
            watched = ", watched INTEGER NOT NULL" if more else ""
            con.execute(
                f"""CREATE TABLE {table} (person INTEGER NOT NULL, id TEXT NOT NULL, {more} position REAL NOT NULL,
                    length REAL NOT NULL, updated REAL NOT NULL{watched}, PRIMARY KEY (person, id))"""
            )
            if old:
                names = ", ".join(old)
                con.execute(f"INSERT INTO {table} (person, {names}) SELECT ?, {names} FROM old_{table}", (first,))
                con.execute(f"DROP TABLE old_{table}")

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

    def save_team(self, sport, code, on):
        """Add one team or remove it. The others stay, so two people can choose at the same time."""
        with self._choosing:
            teams = self.settings()["teams"]
            others = [c for c in teams.get(sport, []) if c != code]
            self.save_settings({"teams": {**teams, sport: others + [code] if on else others}})

    def reset_settings(self):
        """Back to normal playback. The language, sources, teams, streaming services, screensaver, remote, beta versions, what kids see, the TMDB key, channels and history stay."""
        with self._db() as con:
            con.execute(
                """DELETE FROM settings
                   WHERE key NOT IN ('language', 'teams', 'hidden_services', 'screensaver', 'remote', 'beta', 'kids_youtube', 'manager_url', 'manager_inside', 'antenna_url', 'tmdb_key', 'pin')"""
            )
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

    def inside(self):
        """(IPTV Manager's address for the TV, its address for this server), see inside.py."""
        with self._db() as con:
            row = con.execute("SELECT value FROM settings WHERE key = 'manager_inside'").fetchone()
        return json.loads(row["value"]) if row else ("", "")

    def save_inside(self, address, inside):
        with self._db() as con:
            con.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('manager_inside', ?)", (json.dumps([address, inside]),))

    def tmdb_key(self):
        """The TMDB key saved on a page, or "". Kept out of settings(), which any browser at home can read."""
        with self._db() as con:
            row = con.execute("SELECT value FROM settings WHERE key = 'tmdb_key'").fetchone()
        return json.loads(row["value"]) if row else ""

    def save_tmdb_key(self, key):
        with self._db() as con:
            con.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('tmdb_key', ?)", (json.dumps(key),))

    def people(self):
        with self._db() as con:
            rows = con.execute(
                """SELECT id, name, kids, picture, text, version FROM people LEFT JOIN photos ON photos.person = people.id AND picture = ?
                   ORDER BY kids, id""", (PHOTO,)).fetchall()
        return [{"id": r["id"], "name": r["name"], "kids": bool(r["kids"]), "picture": self._picture(r), "text": r["text"]}
                for r in rows]

    @staticmethod
    def _picture(row):
        """The address of the picture on this server, or None for the first letter of the name."""
        if row["version"]:
            return f"/api/people/{row['id']}/photo?v={row['version']}"
        return character_address(row["picture"]) if row["picture"] in CHARACTERS else None

    @staticmethod
    def _name(con, name, person=None):
        name = " ".join(name.split())
        if not name or len(name) > LONGEST_NAME:
            raise ValueError(f"Enter a name of 1 to {LONGEST_NAME} letters")
        if con.execute("SELECT 1 FROM people WHERE name = ? COLLATE NOCASE AND id IS NOT ?", (name, person)).fetchone():
            raise ValueError(f"There is already a {name}")
        return name

    def add_person(self, name, kids):
        with self._db() as con:
            name = self._name(con, name)
            if con.execute("SELECT COUNT(*) FROM people").fetchone()[0] >= MOST_PEOPLE:
                raise ValueError(f"{MOST_PEOPLE} profiles is the most")
            return con.execute("INSERT INTO people (name, kids) VALUES (?, ?)", (name, int(kids))).lastrowid

    def rename_person(self, person, name):
        with self._db() as con:
            con.execute("UPDATE people SET name = ? WHERE id = ?", (self._name(con, name, person), person))

    def save_text(self, person, text):
        """How large the words are on the TV for this person."""
        if text not in TEXT_SIZES:
            raise ValueError("Choose one of the text sizes")
        with self._db() as con:
            con.execute("UPDATE people SET text = ? WHERE id = ?", (text, person))

    def save_character(self, person, character):
        """Show a character for this person, or with None the first letter of the name. A photo is deleted."""
        if character is not None and character not in CHARACTERS:
            raise ValueError("Choose one of the characters")
        with self._db() as con:
            con.execute("BEGIN IMMEDIATE")
            con.execute("UPDATE people SET picture = ? WHERE id = ?", (character, person))
            con.execute("DELETE FROM photos WHERE person = ?", (person,))

    def save_photo(self, person, image):
        if not (image.startswith(b"\xff\xd8\xff") and image.rstrip(b"\0").endswith(b"\xff\xd9")):
            raise ValueError("That isn\u2019t a JPEG picture")
        with self._db() as con:
            con.execute("BEGIN IMMEDIATE")
            if con.execute("UPDATE people SET picture = ? WHERE id = ?", (PHOTO, person)).rowcount:
                version = hashlib.sha256(image).hexdigest()[:16]
                con.execute("INSERT OR REPLACE INTO photos (person, image, version) VALUES (?, ?, ?)", (person, image, version))

    def photo(self, person):
        with self._db() as con:
            row = con.execute("SELECT image FROM photos WHERE person = ?", (person,)).fetchone()
        return row and row["image"]

    def remove_person(self, person):
        """Also forgets their favorites and places. One grown-up always stays."""
        with self._db() as con:
            con.execute("BEGIN IMMEDIATE")
            if not con.execute("SELECT 1 FROM people WHERE NOT kids AND id != ?", (person,)).fetchone():
                raise ValueError("Someone who isn\u2019t a kid has to stay")
            con.execute("DELETE FROM people WHERE id = ?", (person,))
            for table in ("favorites", "watchlist", "movie_places", "episode_places", "photos", "hidden_helps", "put_away"):
                con.execute(f"DELETE FROM {table} WHERE person = ?", (person,))
            self._forget_channels(con)

    def _pin(self):
        with self._db() as con:
            row = con.execute("SELECT value FROM settings WHERE key = 'pin'").fetchone()
        return json.loads(row["value"]) if row else None

    def has_pin(self):
        return self._pin() is not None

    @staticmethod
    def _scramble(pin, salt):
        return hashlib.scrypt(pin.encode(), salt=bytes.fromhex(salt), n=2**14, r=8, p=1).hex()

    def save_pin(self, pin):
        """Four digits, or nothing to remove it. Only a scrambled copy is kept."""
        if pin and not re.fullmatch(r"[0-9]{4}", pin):
            raise ValueError("The PIN is 4 digits")
        with self._db() as con:
            if not pin:
                con.execute("DELETE FROM settings WHERE key = 'pin'")
                return
            salt = secrets.token_hex(16)
            value = json.dumps({"salt": salt, "hash": self._scramble(pin, salt)})
            con.execute("INSERT OR REPLACE INTO settings (key, value) VALUES ('pin', ?)", (value,))

    def pin_fits(self, pin):
        saved = self._pin()
        return saved is None or secrets.compare_digest(saved["hash"], self._scramble(pin, saved["salt"]))

    def kids_choices(self, kind):
        """What was decided for the kids: {id: {"allowed": True, "name": ...}}. Anything else is undecided."""
        with self._db() as con:
            rows = con.execute("SELECT id, allowed, name FROM kids_choices WHERE kind = ?", (kind,))
            return {r["id"]: {"allowed": bool(r["allowed"]), "name": r["name"]} for r in rows}

    def save_kids_choice(self, kind, number, allowed, name=None):
        if kind not in KIDS_KINDS:
            raise ValueError("kind must be channel, movie or series")
        with self._db() as con:
            if number.startswith(FEED) and not allowed:
                con.execute("DELETE FROM kids_choices WHERE kind = ? AND id = ?", (kind, number))
                return
            con.execute(
                """INSERT INTO kids_choices (kind, id, allowed, name) VALUES (?, ?, ?, ?)
                   ON CONFLICT(kind, id) DO UPDATE SET allowed = excluded.allowed, name = COALESCE(excluded.name, name)""",
                (kind, number, int(allowed), name),
            )

    def favorites(self, person):
        """Channel keys, in the order this person chose."""
        with self._db() as con:
            return self._favorites(con, person)

    @staticmethod
    def _favorites(con, person):
        return [r["number"] for r in con.execute("SELECT number FROM favorites WHERE person = ? ORDER BY place, number", (person,))]

    def order_favorites(self, person, numbers):
        """Put the named favorites in this order. One that isn't named, such as a hidden channel, stays where it is."""
        with self._db() as con:
            con.execute("BEGIN IMMEDIATE")
            now = self._favorites(con, person)
            named = [n for n in dict.fromkeys(numbers) if n in now]
            left = iter(named)
            con.executemany("UPDATE favorites SET place = ? WHERE person = ? AND number = ?",
                            [(place, person, next(left) if n in named else n) for place, n in enumerate(now, 1)])

    @staticmethod
    def _save_favorite(con, person, number):
        con.execute(
            """INSERT OR IGNORE INTO favorites (person, number, place)
               SELECT ?, ?, COALESCE(MAX(place), 0) + 1 FROM favorites WHERE person = ?""",
            (person, number, person),
        )

    def save_favorite(self, person, number, favorite):
        with self._db() as con:
            if favorite:
                self._save_favorite(con, person, number)
            else:
                con.execute("DELETE FROM favorites WHERE person = ? AND number = ?", (person, number))
                self._forget_channels(con)

    def added_channels(self):
        """Channels from the provider that are somebody's favorite, with the provider's name to find each one again."""
        with self._db() as con:
            return {r["key"]: {"provider_name": r["provider_name"], "title": r["title"], "tag": r["tag"], "image": r["image"]}
                    for r in con.execute("SELECT * FROM added_channels")}

    def add_channel(self, person, key, channel):
        with self._db() as con:
            con.execute("BEGIN IMMEDIATE")
            con.execute("INSERT OR REPLACE INTO added_channels (key, provider_name, title, tag, image) VALUES (?, ?, ?, ?, ?)",
                        (key, channel["provider_name"], channel["title"], channel["tag"], channel.get("image")))
            self._save_favorite(con, person, key)

    def save_channel_images(self, images):
        with self._db() as con:
            con.executemany("UPDATE added_channels SET image = ? WHERE key = ?", [(image, key) for key, image in images.items()])

    def move_channels(self, moved):
        """The provider gave these channels other numbers: {old key: new key}. Two can trade places."""
        with self._db() as con:
            con.execute("BEGIN IMMEDIATE")
            for table, column in (("added_channels", "key"), ("favorites", "number"), ("channels", "number"), ("sessions", "number")):
                for old in moved:
                    con.execute(f"UPDATE {table} SET {column} = ? WHERE {column} = ?", (f"moving {old}", old))
                for old, new in moved.items():
                    con.execute(f"UPDATE OR REPLACE {table} SET {column} = ? WHERE {column} = ?", (new, f"moving {old}"))

    @staticmethod
    def _forget_channels(con):
        con.execute("DELETE FROM added_channels WHERE key NOT IN (SELECT number FROM favorites)")

    def channel_choices(self):
        with self._db() as con:
            return {
                r["number"]: {"shown": bool(r["shown"]), "preset": r["preset"], "network": r["network"]}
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

    def merge(self, lineup):
        """Lineup rows with the saved choices applied, by number."""
        choices = self.channel_choices()
        blank = {"shown": True, "preset": None, "network": None}
        rows = [{**c, **choices.get(c.get("key", c["number"]), blank)} for c in lineup]

        def order(row):
            try:
                return float(row["number"])
            except ValueError:
                return float("inf")

        rows.sort(key=order)
        return rows

    def save_session(self, s):
        with self._db() as con:
            con.execute(
                """INSERT INTO sessions (id, started, number, name, preset, watched, stops, stopped, feed)
                   VALUES (:id, :started, :number, :name, :preset, :watched, :stops, :stopped, :feed)
                   ON CONFLICT(id) DO UPDATE SET preset = excluded.preset, watched = excluded.watched,
                     stops = excluded.stops, stopped = excluded.stopped""",
                {**s, "started": time.time() - s["watched"]},
            )
            con.execute("DELETE FROM sessions WHERE started < ?", (time.time() - HISTORY_DAYS * 86400,))

    def viewing(self, days, antenna=False):
        """Recent sessions of IPTV channels, without what was watched before a channel was forgotten. Games are on any channel."""
        with self._db() as con:
            return [dict(r) for r in con.execute(
                """SELECT s.* FROM sessions s LEFT JOIN channels c ON c.number = s.number
                   WHERE s.started + s.watched > ? AND s.started > COALESCE(c.forgotten, 0)
                     AND (? OR s.number NOT LIKE 'ant:%') AND s.number != 'Game'""", (time.time() - days * 86400, antenna))]

    def forget_viewing(self, number):
        """Auto starts over on this channel. The list of stops stays."""
        with self._db() as con:
            con.execute("INSERT OR IGNORE INTO channels (number) VALUES (?)", (number,))
            con.execute("UPDATE channels SET forgotten = ? WHERE number = ?", (time.time(), number))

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

    def details(self, kind, number=None):
        """The saved details of every title, or of one, by id."""
        with self._db() as con:
            return {
                r["id"]: {"at": r["at"], "ok": bool(r["ok"]), "details": json.loads(r["value"]) if r["value"] else None}
                for r in con.execute(f"SELECT * FROM {DETAILS_TABLES[kind]} WHERE ? IS NULL OR id = ?", (number, number))
            }

    def save_details(self, kind, number, details):
        """None means the provider had none. Any details saved earlier stay."""
        with self._db() as con:
            con.execute(
                f"""INSERT INTO {DETAILS_TABLES[kind]} (id, at, ok, value) VALUES (?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET at = excluded.at, ok = excluded.ok, value = COALESCE(excluded.value, value)""",
                (number, time.time(), int(details is not None), None if details is None else json.dumps(details)),
            )

    def helps(self, person):
        """What Home on the TV still explains to this person. A help goes away when they hide it, or when it is in use."""
        with self._db() as con:
            done = {r["name"] for r in con.execute("SELECT name FROM hidden_helps WHERE person = ?", (person["id"],))}
            if con.execute("SELECT 1 FROM watchlist WHERE person = ?", (person["id"],)).fetchone():
                done.add("watchlist")
        if person["kids"]:
            done |= {"streaming", "teams"}
        if any(self.settings()["teams"].values()):
            done.add("teams")
        return [name for name in HELPS if name not in done]

    def hide_help(self, person, name):
        if name not in HELPS:
            raise ValueError("No such help")
        with self._db() as con:
            con.execute("INSERT OR IGNORE INTO hidden_helps (person, name) VALUES (?, ?)", (person, name))

    def watchlist(self, person, kind):
        """When this person put each title on their watchlist, by id. kind is "movies" or "series"."""
        with self._db() as con:
            rows = con.execute("SELECT id, added FROM watchlist WHERE person = ? AND kind = ?", (person, kind))
            return {r["id"]: r["added"] for r in rows}

    def save_listed(self, person, kind, number, listed):
        with self._db() as con:
            if listed:
                con.execute("INSERT OR IGNORE INTO watchlist VALUES (?, ?, ?, ?)", (person, kind, number, time.time()))
            else:
                con.execute("DELETE FROM watchlist WHERE person = ? AND kind = ? AND id = ?", (person, kind, number))

    def put_away(self, person, kind):
        """When this person took each title out of Continue watching, by id. Their place in it is kept."""
        with self._db() as con:
            rows = con.execute("SELECT id, at FROM put_away WHERE person = ? AND kind = ?", (person, kind))
            return {r["id"]: r["at"] for r in rows}

    def save_put_away(self, person, kind, number, away):
        with self._db() as con:
            if away:
                con.execute("INSERT OR REPLACE INTO put_away VALUES (?, ?, ?, ?)", (person, kind, number, time.time()))
            else:
                con.execute("DELETE FROM put_away WHERE person = ? AND kind = ? AND id = ?", (person, kind, number))

    def tv_names(self):
        """What the family calls each TV, by the name the TV gives itself."""
        with self._db() as con:
            return {r["tv"]: r["name"] for r in con.execute("SELECT tv, name FROM tv_names")}

    def name_tv(self, tv, name):
        """An empty name brings back the TV's own."""
        name = " ".join(name.split())
        with self._db() as con:
            if name and name != tv:
                con.execute("INSERT OR REPLACE INTO tv_names VALUES (?, ?)", (tv, name))
            else:
                con.execute("DELETE FROM tv_names WHERE tv = ?", (tv,))

    def tv_versions(self):
        """The version of the app on each TV, by the name the TV gives itself. A TV that is gone drops out after a while."""
        with self._db() as con:
            return {r["tv"]: r["version"] for r in con.execute(
                "SELECT tv, version FROM tv_versions WHERE at > ? ORDER BY at DESC LIMIT ?", (time.time() - TV_DAYS * 86400, TVS))}

    def save_tv_version(self, tv, version):
        with self._db() as con:
            con.execute("INSERT OR REPLACE INTO tv_versions VALUES (?, ?, ?)", (tv, version, time.time()))
            con.execute("DELETE FROM tv_versions WHERE tv NOT IN (SELECT tv FROM tv_versions ORDER BY at DESC LIMIT ?)", (TVS,))

    def in_use(self, kind):
        """The titles somebody has on a watchlist or has started, by id."""
        places = {"movies": "SELECT id FROM movie_places", "series": "SELECT series FROM episode_places"}[kind]
        with self._db() as con:
            return {r[0] for r in con.execute(f"SELECT id FROM watchlist WHERE kind = ? UNION {places}", (kind,))}

    def movie_places(self, person):
        with self._db() as con:
            return {r["id"]: dict(r) for r in con.execute("SELECT * FROM movie_places WHERE person = ?", (person,))}

    def save_movie_place(self, person, number, position, length):
        with self._db() as con:
            con.execute(
                "INSERT OR REPLACE INTO movie_places (person, id, position, length, updated) VALUES (?, ?, ?, ?, ?)",
                (person, number, position, length, time.time()),
            )

    def finished(self, person, part):
        """What this person watched to the end, or at least this part of, the latest first, as (kind, id). A series counts from its first finished episode."""
        with self._db() as con:
            return [(r["kind"], r["id"]) for r in con.execute(
                """SELECT 'movie' AS kind, id, updated FROM movie_places
                   WHERE person = ? AND length > 0 AND position >= length * ?
                   UNION ALL SELECT 'series', series, MAX(updated) FROM episode_places WHERE person = ? AND watched GROUP BY series
                   ORDER BY updated DESC""", (person, part, person))]

    def episode_places(self, person, series=None):
        """Episodes this person played or marked, by id."""
        with self._db() as con:
            rows = con.execute(
                "SELECT * FROM episode_places WHERE person = ? AND (? IS NULL OR series = ?)", (person, series, series)
            )
            return {r["id"]: {**dict(r), "watched": bool(r["watched"])} for r in rows}

    def save_episode_place(self, person, series, episode, position, length, started, finished):
        """Where an episode was left.

        A first look shorter than `started` seconds isn't kept. Once an episode counts as watched it
        stays watched, so playing it again doesn't lose the mark.
        """
        with self._db() as con:
            if position < started:
                con.execute(
                    "UPDATE episode_places SET position = ?, length = ? WHERE person = ? AND id = ?",
                    (position, length, person, episode),
                )
                return
            con.execute(
                """INSERT INTO episode_places (person, id, series, position, length, updated, watched)
                   VALUES (?, ?, ?, ?, ?, ?, ?)
                   ON CONFLICT(person, id) DO UPDATE SET position = excluded.position, length = excluded.length,
                     updated = excluded.updated, watched = MAX(watched, excluded.watched)""",
                (person, episode, series, position, length, time.time(), int(position >= length * finished)),
            )

    def mark_episode(self, person, series, episode, watched):
        with self._db() as con:
            con.execute("DELETE FROM episode_places WHERE person = ? AND id = ?", (person, episode))
            if watched:
                con.execute(
                    """INSERT INTO episode_places (person, id, series, position, length, updated, watched)
                       VALUES (?, ?, ?, 0, 0, ?, 1)""",
                    (person, episode, series, time.time()),
                )
