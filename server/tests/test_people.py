"""Who is watching: favorites and places by person, the PIN, and what the kids can see."""

import os
import sqlite3
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from fastapi.testclient import TestClient
from store import DEFAULTS, Store
from streaming import KidsStreaming

KEY = "not-a-real-key"
MOVIES = [{"id": n, "title": t, "year": "2001", "is_4k": False, "added": ""} for n, t in (("71", "Grown-up Film"), ("72", "Family Film"))]
SERIES = [{"id": n, "title": t, "year": "2001", "is_4k": False, "added": ""} for n, t in (("81", "Grown-up Show"), ("82", "Family Show"))]
RATINGS = {1: ["TV-PG"], 2: ["TV-MA"], 3: [], 4: ["TV-G", "TV-14"]}


class PeopleTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)     # details may still be saving
        self.addCleanup(self.tmp.cleanup)
        self.asked, self.searched = [], []
        self.lineup = [{"number": "5", "name": "CARTOONS HD"}, {"number": "6", "name": "NEWS"}]
        self.http = TestClient(main.create_app(
            self.tmp.name, "http://manager.test", movie_pause=0, tmdb_key=KEY, tmdb=self.tmdb, find=self.find,
            fetch=lambda base: self.lineup, search=self.search, schedule=self.offline, pictures=self.offline,
            manager_guide=self.offline, antenna_guide=self.offline,
            antenna=lambda base: [{"number": "13.1", "name": "KIDS", "url": "http://10.0.0.9:5004/auto/v13.1"}],
            movies=lambda base: {"movies": MOVIES}, series_list=lambda base: {"series": SERIES}, pick=lambda *args: None,
            movie=lambda base, number: {"id": number, "seconds": 6000},
            series=lambda base, number: {"id": number, "episodes": [{"id": "501", "season": 1, "number": 1, "name": "One", "seconds": 3000}]},
        ))
        self.store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        self.store.save_address("antenna", "http://10.0.0.9")
        self.me = self.store.people()[0]["id"]

    def offline(self, *args):
        raise OSError("tests stay off the network")

    def search(self, base, words):
        self.searched.append(words)
        return [{"id": "900", "name": "24/7: PUPPIES", "group": "KIDS"}, {"id": "901", "name": "PUPPIES", "group": "XXX"}]

    def tmdb(self, key, path, query):
        self.asked.append((path, query))
        if path.startswith("genre/"):
            return {"genres": []}
        if path.endswith("/content_ratings"):
            return {"results": [{"iso_3166_1": "US", "rating": r} for r in RATINGS[int(path.split("/")[1])]]
                    + [{"iso_3166_1": "DE", "rating": "0"}]}
        if query["with_watch_providers"] != "15" or query["page"] > 1:
            return {"results": []}
        if path == "discover/movie":
            return {"results": [{"id": 9, "title": "Streamed Film", "release_date": "2026-02-01"}]}
        return {"results": [{"id": n, "name": f"Show {n}", "first_air_date": "2026-01-01"} for n in RATINGS]}

    def find(self, base, titles, language):
        numbers = {"Streamed Film": "91", **{f"Show {n}": f"10{n}" for n in RATINGS}}
        return [{"id": numbers[t["title"]], "is_4k": False, "id_4k": None} for t in titles]

    def add(self, name, kids=False):
        reply = self.http.post("/api/people", json={"name": name, "kids": kids})
        self.assertEqual(reply.status_code, 200, reply.text)
        return reply.json()["id"]

    def get(self, path, person=None):
        reply = self.http.get(path, params=None if person is None else {"person": person})
        self.assertEqual(reply.status_code, 200, reply.text)
        return reply.json()

    def put(self, path, person=None, **body):
        return self.http.put(path, params=None if person is None else {"person": person}, json=body).status_code

    def on_home(self, person=None):
        config = self.get("/api/config", person)
        return [c.get("key", c["number"]) for c in config["channels"] + config["antenna"] if c["favorite"]]

    def make_kids_rows(self):
        KidsStreaming(self.store, KEY, self.tmdb, self.find).refresh("http://manager.test")

    def test_an_older_database_goes_to_the_first_person(self):
        with tempfile.TemporaryDirectory() as old:
            path = os.path.join(old, "iptv-me.db")
            con = sqlite3.connect(path)
            con.executescript("""
                CREATE TABLE channels (number TEXT PRIMARY KEY, shown INTEGER NOT NULL DEFAULT 1, preset TEXT, position INTEGER,
                                       network TEXT, favorite INTEGER NOT NULL DEFAULT 0);
                INSERT INTO channels VALUES ('5', 1, 'FAST', 2, NULL, 1), ('6', 0, NULL, NULL, NULL, 0);
                CREATE TABLE movie_places (id TEXT PRIMARY KEY, position REAL NOT NULL, length REAL NOT NULL, updated REAL NOT NULL);
                INSERT INTO movie_places VALUES ('71', 500, 6000, 3);
                CREATE TABLE episode_places (id TEXT PRIMARY KEY, series TEXT NOT NULL, position REAL NOT NULL, length REAL NOT NULL,
                                             updated REAL NOT NULL, watched INTEGER NOT NULL);
                INSERT INTO episode_places VALUES ('501', '81', 0, 3000, 4, 1);
                CREATE TABLE people (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, kids INTEGER NOT NULL DEFAULT 0);
            """)
            con.close()
            for _ in range(2):          # opening it again changes nothing more
                store = Store(path)
                (first,) = store.people()
                self.assertFalse(first["kids"])
                self.assertIsNone(first["picture"])
                self.assertEqual(store.favorites(first["id"]), ["5"])
                self.assertEqual(store.channel_choices()["5"], {"shown": True, "preset": "FAST", "network": None})
                self.assertEqual(store.movie_places(first["id"])["71"]["position"], 500)
                self.assertTrue(store.episode_places(first["id"], "81")["501"]["watched"])

    def test_older_favorites_keep_the_order_they_showed_in(self):
        with tempfile.TemporaryDirectory() as old:
            path = os.path.join(old, "iptv-me.db")
            con = sqlite3.connect(path)
            con.executescript("""
                CREATE TABLE favorites (person INTEGER NOT NULL, number TEXT NOT NULL, PRIMARY KEY (person, number));
                INSERT INTO favorites VALUES (1, '72'), (1, 'ant:13.1'), (1, '9'), (1, 'ant:8.1'), (2, '9'), (2, '100');
            """)
            con.close()
            store = Store(path)
            self.assertEqual(store.favorites(1), ["ant:8.1", "ant:13.1", "9", "72"])
            self.assertEqual(store.favorites(2), ["9", "100"])
            store.order_favorites(1, ["72", "9", "ant:13.1", "ant:8.1"])
            self.assertEqual(Store(path).favorites(1), ["72", "9", "ant:13.1", "ant:8.1"])      # opening it again keeps the order

    def order(self, person):
        return self.get("/api/config", person)["favorites"]

    def test_everyone_puts_their_favorites_in_their_own_order(self):
        other = self.add("Other")
        for person in (self.me, other):
            for key in ("6", "ant:13.1", "5"):          # a new one goes to the end
                self.put(f"/api/channels/{key}", person, favorite=True)
        self.assertEqual(self.order(self.me), ["6", "ant:13.1", "5"])
        self.assertEqual(self.put("/api/favorites", self.me, channels=["5", "6", "ant:13.1"]), 200)
        self.assertEqual((self.order(self.me), self.order(other)), (["5", "6", "ant:13.1"], ["6", "ant:13.1", "5"]))
        self.assertEqual([c["key"] for c in self.get("/api/favorites", self.me)["channels"]], ["5", "6", "ant:13.1"])
        self.put("/api/channels/5", self.me, favorite=True)       # it already is one, so it stays put
        self.assertEqual(self.order(self.me)[0], "5")
        self.put("/api/channels/5", self.me, favorite=False)
        self.put("/api/channels/5", self.me, favorite=True)
        self.assertEqual(self.order(self.me), ["6", "ant:13.1", "5"])

    def test_an_order_moves_only_the_favorites_it_names(self):
        for key in ("6", "ant:13.1", "5"):
            self.put(f"/api/channels/{key}", favorite=True)
        self.put("/api/channels/ant:13.1", shown=False)
        self.assertEqual([c["key"] for c in self.get("/api/favorites")["channels"]], ["6", "5"])
        self.assertEqual(self.put("/api/favorites", channels=["5", "999", "5", "6"]), 200)
        self.assertEqual(self.order(self.me), ["5", "ant:13.1", "6"])
        self.assertEqual(self.put("/api/favorites", channels=["5" * 21]), 422)
        self.assertEqual(self.put("/api/favorites", channels="5"), 422)

    def test_everyone_has_their_own_favorites_and_places(self):
        other = self.add("Other")
        self.assertEqual(self.put("/api/channels/5", favorite=True), 200)      # an older app names nobody
        self.assertEqual(self.put("/api/channels/ant:13.1", other, favorite=True), 200)
        self.assertEqual((self.on_home(), self.on_home(self.me), self.on_home(other)), (["5"], ["5"], ["ant:13.1"]))
        self.assertEqual({c["number"]: c["favorites"] for c in self.get("/api/channels")["channels"]}, {"5": [self.me], "6": []})
        self.put("/api/movies/71/place", other, position=600, length=6000)
        self.put("/api/series/81/episodes/501/watched", other, watched=True)
        for person, position, watched in ((self.me, 0, False), (other, 600, True)):
            self.assertEqual(self.get("/api/movies/71", person)["position"], position)
            self.assertEqual(self.get("/api/series/81", person)["episodes"][0]["watched"], watched)
        self.assertEqual(self.put("/api/movies/71/put-away", other), 200)
        self.assertEqual((self.store.put_away(self.me, "movies"), list(self.store.put_away(other, "movies"))), ({}, ["71"]))
        self.store.save_listed(other, "movies", "71", True)
        self.assertEqual(self.http.delete(f"/api/people/{other}").status_code, 200)
        self.assertEqual((self.store.watchlist(other, "movies"), self.store.put_away(other, "movies")), ({}, {}))
        self.assertEqual(self.http.get("/api/config", params={"person": other}).status_code, 404)
        self.assertNotEqual(self.add("New"), other)         # a TV that still has the old number must not get somebody else

    def test_names_and_who_has_to_stay(self):
        kids = self.add("Kids", kids=True)
        for bad in ("", "  ", "x" * 21, "kids"):
            self.assertEqual(self.http.post("/api/people", json={"name": bad}).status_code, 422, bad)
        self.assertEqual(self.http.delete(f"/api/people/{self.me}").status_code, 422)
        self.assertEqual(self.put(f"/api/people/{self.me}", name="  First   One "), 200)
        self.assertEqual(self.put("/api/people/99", name="Nobody"), 404)
        self.assertEqual(self.get("/api/people"), {"people": [
            {"id": self.me, "name": "First One", "kids": False, "picture": None, "text": "normal"}, {"id": kids, "name": "Kids", "kids": True, "picture": None, "text": "normal"}], "pin": False})

    def picture(self, person):
        return next(p["picture"] for p in self.get("/api/people")["people"] if p["id"] == person)

    def test_a_character_for_a_profile(self):
        offered = self.get("/api/characters")["characters"]
        self.assertGreaterEqual(len(offered), 12)
        for c in offered:
            reply = self.http.get(c["picture"])
            self.assertEqual((reply.status_code, reply.headers["content-type"]), (200, "image/png"), c["id"])
        where = f"/api/people/{self.me}/character"
        self.assertEqual(self.put(where, character="owl"), 200)
        self.assertIn("/owl.png", self.picture(self.me))
        for bad in ("", "photo", "../icon-192"):
            self.assertEqual(self.put(where, character=bad), 422, bad)
        self.assertEqual(self.put("/api/people/99/character", character="owl"), 404)
        self.assertEqual(self.put(where, character=None), 200)
        self.assertIsNone(self.picture(self.me))

    def test_a_photo_for_a_profile(self):
        one, two = (b"\xff\xd8\xff" + bytes([n]) * 50 + b"\xff\xd9" for n in (1, 2))
        where = f"/api/people/{self.me}/photo"
        send = lambda image, to=where: self.http.put(to, content=image, headers={"Content-Type": "image/jpeg"}).status_code
        self.assertEqual(self.http.get(where).status_code, 404)
        self.assertEqual(send(one), 200)
        first = self.picture(self.me)
        reply = self.http.get(first)
        self.assertEqual((reply.content, reply.headers["content-type"]), (one, "image/jpeg"))
        self.assertEqual(send(two), 200)
        self.assertNotEqual(self.picture(self.me), first)   # a new address, so no TV keeps the old photo
        for bad, code in ((b"", 422), (b"<script>", 422), (one[:-2], 422), (one[:-2] + b"x" * main.PHOTO_MAX_BYTES, 413)):
            self.assertEqual(send(bad), code)
        self.assertEqual(self.http.get(self.picture(self.me)).content, two)
        self.assertEqual(send(one, "/api/people/99/photo"), 404)
        self.put(f"/api/people/{self.me}/character", character="fox")
        self.assertIsNone(self.store.photo(self.me))        # not kept once it isn't shown
        other = self.add("Other")
        send(one, f"/api/people/{other}/photo")
        self.assertEqual(self.http.delete(f"/api/people/{other}").status_code, 200)
        self.assertIsNone(self.store.photo(other))

    def test_the_pin(self):
        check = lambda pin: self.http.post("/api/pin/check", json={"pin": pin})
        self.assertTrue(check("").json()["ok"])             # no PIN yet
        for bad in ("123", "12345", "12a4", "\u0661\u0662\u0663\u0664"):
            self.assertEqual(self.put("/api/pin", pin=bad), 422, bad)
        self.assertEqual(self.put("/api/pin", pin="1234"), 200)
        self.assertTrue(self.get("/api/people")["pin"])
        self.assertEqual(self.http.post("/api/settings/reset", json={"confirm": True}).status_code, 200)
        self.assertEqual(self.get("/api/settings"), DEFAULTS)       # the PIN is not shown with the settings
        self.assertEqual([check(p).json().get("ok") for p in ("0000", "1234", "1", "2", "3", "4", "5")], [False, True] + [False] * 5)
        self.assertEqual(check("1234").status_code, 429)
        with mock.patch("main.time.monotonic", return_value=main.time.monotonic() + main.PIN_WAIT_SECONDS + 1):
            self.assertTrue(check("1234").json()["ok"])
        self.put("/api/pin", pin="")
        self.assertFalse(self.get("/api/people")["pin"])

    def test_kids_start_with_nothing_and_have_no_way_around_it(self):
        kids = self.add("Kids", kids=True)
        config = self.get("/api/config", kids)
        self.assertEqual((config["channels"], config["antenna"], config["sports"]), ([], [], []))
        self.assertEqual(self.get("/api/movies", kids)["movies"], [])
        self.assertEqual(self.get("/api/series", kids)["series"], [])
        self.assertEqual(self.get("/api/guide", kids), {"channels": {}})
        self.assertEqual(self.get("/api/streaming", kids)["rows"], [])
        for path, code in (("games/nfl", 403), ("search?kind=movie&q=film", 403), ("movies/71", 404), ("series/81", 404)):
            self.assertEqual(self.http.get(f"/api/{path}{'&' if '?' in path else '?'}person={kids}").status_code, code, path)
        place = {"position": 600, "length": 6000}
        for path, body, code in (("movies/71/picked", {}, 403), ("series/81/picked", {}, 403), ("movies/71/place", place, 404),
                                 ("series/81/episodes/501/place", place, 404), ("series/81/episodes/501/watched", {"watched": True}, 404),
                                 ("movies/71/watchlist", {}, 404), ("series/81/watchlist", {}, 404), ("channels/5", {"favorite": True}, 403),
                                 ("favorites", {"channels": ["5"]}, 403)):
            self.assertEqual(self.put(f"/api/{path}", kids, **body), code, path)
        self.assertEqual(self.store.kids_choices("movie"), {})      # asking for a title must not allow it

    def test_kids_see_only_what_is_allowed(self):
        kids = self.add("Kids", kids=True)
        for path in ("channel/5", "channel/ant:13.1", "movie/72", "series/82"):
            self.assertEqual(self.put(f"/api/kids/{path}", allowed=True), 200)
        self.assertEqual(self.put("/api/kids/channel/feed:900", allowed=True, name="PUPPIES"), 200)
        self.assertEqual(self.on_home(kids), ["feed:900", "5", "ant:13.1"])
        self.assertEqual(self.get("/api/config", kids)["favorites"], [])
        feed = self.get("/api/config", kids)["channels"][0]
        self.assertEqual((feed["name"], feed["path"]), ("PUPPIES", "/api/tv/channels/900/stream"))
        self.assertEqual(self.on_home(), [])
        self.assertEqual([m["id"] for m in self.get("/api/movies", kids)["movies"]], ["72"])
        self.assertEqual([m["id"] for m in self.get("/api/series", kids)["series"]], ["82"])
        self.assertEqual(self.get("/api/movies/72", kids)["title"], "Family Film")
        self.put("/api/channels/5", shown=False)            # hidden from the grown-ups' lists only
        self.assertIn("5", self.on_home(kids))
        listed = self.get("/api/kids")
        self.assertEqual([c["id"] for c in listed["channels"] if c["allowed"]], ["ant:13.1", "5"])
        self.assertEqual([m["id"] for m in listed["movies"] if m["allowed"]], ["72"])
        self.put("/api/kids/channel/feed:900", allowed=False)
        self.assertEqual(self.get("/api/kids")["feed"], [])

    def test_a_channel_number_that_changed_hands_is_not_allowed(self):
        kids = self.add("Kids", kids=True)
        self.put("/api/kids/channel/5", allowed=True)
        self.assertEqual(self.on_home(kids), ["5"])
        with mock.patch("main.LINEUP_FRESH_SECONDS", -1):
            self.lineup = [{"number": "5", "name": "LATE MOVIES"}]
            self.assertEqual(self.on_home(kids), [])
            self.assertFalse(any(c["allowed"] for c in self.get("/api/kids")["channels"]))

    def test_choices_that_make_no_sense(self):
        for path, code in (("channel/77", 404), ("channel/feed:x", 404), ("channel/feed:1%2F2", 404), ("movie/x", 404), ("game/1", 422)):
            self.assertEqual(self.put(f"/api/kids/{path}", allowed=True), code, path)

    def test_finding_a_channel_in_the_feed_leaves_out_adult_ones(self):
        self.assertEqual(self.get("/api/kids/find?q=pup")["channels"], [{"id": "feed:900", "name": "PUPPIES", "group": "KIDS"}])
        self.assertEqual(self.http.get("/api/kids/find?q=p").status_code, 422)

    def test_rows_for_kids_hold_only_family_ratings(self):
        self.make_kids_rows()
        self.assertEqual(self.asked, [])                    # nobody to make them for
        kids = self.add("Kids", kids=True)
        self.make_kids_rows()
        for path, query in self.asked:
            if path == "discover/movie":
                self.assertEqual((query["certification_country"], query["certification"]), ("US", "G|PG"))
        rows = self.get("/api/streaming", kids)["rows"]
        self.assertEqual({t["title"] for row in rows for t in row["titles"]}, {"Streamed Film", "Show 1"})
        self.assertEqual(rows[0]["name"], "New for kids")
        self.assertEqual(self.get("/api/streaming", self.me)["rows"], [])
        asked = [path for path, _ in self.asked if "content_ratings" in path]
        self.assertEqual(asked.count("tv/1/content_ratings"), 1)        # remembered
        self.assertEqual([t["id"] for t in self.get("/api/kids")["automatic"]], ["101", "91"])

    def test_a_grown_up_can_block_a_title_from_the_rows(self):
        kids = self.add("Kids", kids=True)
        self.make_kids_rows()
        self.assertEqual(self.http.get("/api/movies/91", params={"person": kids}).status_code, 200)
        self.assertEqual(self.put("/api/kids/movie/91", allowed=False), 200)
        self.assertEqual(self.http.get("/api/movies/91", params={"person": kids}).status_code, 404)
        self.assertNotIn("Streamed Film", str(self.get("/api/streaming", kids)))
        self.assertEqual(self.put("/api/movies/91/place", kids, position=600, length=6000), 404)

    def test_what_a_kid_started_stays_after_the_rows_change(self):
        kids = self.add("Kids", kids=True)
        self.make_kids_rows()
        self.assertEqual(self.put("/api/movies/91/place", kids, position=600, length=6000), 200)
        self.assertEqual(self.put("/api/series/101/episodes/501/place", kids, position=600, length=3000), 200)
        self.store.cache_put("streaming.kids", {"at": 0, "language": "en", "rows": []})
        self.assertEqual([(m["id"], m["position"]) for m in self.get("/api/movies", kids)["movies"]], [("91", 600)])
        self.assertEqual([m["id"] for m in self.get("/api/series", kids)["series"]], ["101"])
        self.assertIn({"id": "91", "title": "Streamed Film", "year": "2026", "allowed": True}, self.get("/api/kids")["movies"])


    def helps(self, person):
        return self.get("/api/config", person)["helps"]

    def test_a_person_hides_a_help_for_themself(self):
        other, kids = self.add("Other"), self.add("Kids", kids=True)
        self.assertEqual(self.helps(self.me), ["watchlist", "teams"])           # there is a key for the streaming rows
        self.assertEqual(self.helps(kids), ["watchlist"])
        self.assertEqual(self.put("/api/helps/teams/hidden", self.me), 200)
        self.assertEqual(self.helps(self.me), ["watchlist"])
        self.assertEqual(self.helps(other), ["watchlist", "teams"])
        self.assertEqual(self.put("/api/helps/nonsense/hidden", self.me), 422)
        self.http.delete(f"/api/people/{self.me}")
        self.assertNotIn("teams", [r[0] for r in sqlite3.connect(self.store.path).execute("SELECT name FROM hidden_helps")])

    def test_a_help_goes_away_when_it_is_in_use(self):
        self.store.save_listed(self.me, "movies", "71", True)
        self.assertEqual(self.helps(self.me), ["teams"])
        self.assertEqual(self.put("/api/teams/nfl/CHI", self.me), 200)
        self.assertEqual(self.helps(self.me), [])
        plain = TestClient(main.create_app(self.tmp.name + "/plain", "", tmdb_key=None, tmdb=self.tmdb, fetch=self.offline))
        self.assertEqual(plain.get("/api/config").json()["helps"], ["watchlist", "streaming", "teams"])

    def test_teams_are_chosen_one_by_one(self):
        kids = self.add("Kids", kids=True)
        teams = lambda: {k: v for k, v in self.get("/api/settings")["teams"].items() if v}
        for team in ("nfl/CHI", "nfl/DET", "nba/CHI", "nfl/CHI"):
            self.assertEqual(self.put(f"/api/teams/{team}", self.me), 200)
        self.assertEqual(teams(), {"nfl": ["DET", "CHI"], "nba": ["CHI"]})
        self.assertEqual(self.http.delete("/api/teams/nfl/DET").status_code, 200)
        self.assertEqual(teams(), {"nfl": ["CHI"], "nba": ["CHI"]})
        self.assertEqual(self.put("/api/teams/nfl/XXX", self.me), 422)
        self.assertEqual(self.put("/api/teams/chess/CHI", self.me), 422)
        self.assertEqual(self.put("/api/teams/nfl/DET", kids), 403)


if __name__ == "__main__":
    unittest.main()
