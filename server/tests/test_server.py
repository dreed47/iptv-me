import os
import sqlite3
import sys
import tempfile
import time
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from urllib.error import HTTPError

from fastapi.testclient import TestClient

import main
from store import DEFAULTS, LANGUAGES, Store

LINEUP = [{"number": n, "name": f"Ch {n}"} for n in ("72", "9", "18.1")]

STATIONS = [{"GuideNumber": n, "GuideName": name, "AudioCodec": audio, "URL": f"http://10.0.0.9:5004/auto/v{n}", **more}
            for n, name, audio, more in (("19.1", "WAAA-HD", "AC3", {}), ("8.1", "FOX", "AC3", {}),
                                         ("103.1", "WBBB-NG", "AC4", {"DRM": 1}), ("9", "PBS", "AC3", {}))]


def xmltv(number, *shows):
    at = lambda hours: time.strftime("%Y%m%d%H%M%S +0000", time.gmtime(time.time() + hours * 3600))
    rows = "".join(f'<programme channel="x" start="{at(a)}" stop="{at(b)}"><title>{t}</title></programme>' for a, b, t in shows)
    return f'<tv><channel id="x"><display-name>{number} Name</display-name><lcn>{number}</lcn></channel>{rows}</tv>'


class ServerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.rows, self.stations = LINEUP, STATIONS
        self.asked, self.picture_asks, self.guide = [], [], None
        self.xml, self.guide_asks = {}, []
        self.http = self.client()

    def client(self, address="http://manager.test"):
        return TestClient(main.create_app(
            self.tmp.name, address, fetch=self.fetch, antenna=self.fetch_antenna, schedule=self.schedule, search=self.search,
            pictures=self.pictures, manager_guide=lambda base: self.listings("manager", base),
            antenna_guide=lambda base: self.listings("antenna", base)))

    def fetch_antenna(self, base):
        if self.stations is None:
            raise OSError("down")
        return main.parse_antenna(self.stations)

    def pictures(self, base):
        self.picture_asks.append(base)
        if self.guide is None:
            raise OSError("down")
        return main.parse_pictures(self.guide)

    def listings(self, kind, base):
        self.guide_asks.append((kind, base))
        if kind not in self.xml:
            raise OSError("down")
        return self.xml[kind]

    def schedule(self):
        raise OSError("tests stay off the internet")

    def search(self, base, words):
        raise OSError("tests stay off the network")

    def fetch(self, base):
        self.asked.append(base)
        if isinstance(self.rows, Exception):
            raise self.rows
        if self.rows is None:
            raise OSError("down")
        return self.rows

    def numbers(self, http=None):
        return [c["number"] for c in (http or self.http).get("/api/config").json()["channels"]]

    def test_data_stays_in_the_temp_folder(self):
        self.assertFalse(hasattr(main, "app"))  # importing main must not open real data
        self.assertEqual(os.listdir(self.tmp.name), ["iptv-me.db"])

    def test_defaults_then_saved_settings_survive_a_restart(self):
        self.assertEqual(self.http.get("/api/settings").json(), DEFAULTS)
        r = self.http.put("/api/settings", json={"changes": {"default_preset": "FAST", "teams": {"nfl": ["PIT", "CIN"]}}})
        self.assertEqual(r.status_code, 200)
        saved = self.client().get("/api/settings").json()
        self.assertEqual((saved["default_preset"], saved["teams"]), ("FAST", {**DEFAULTS["teams"], "nfl": ["PIT", "CIN"]}))

    def test_bad_settings_change_nothing(self):
        for bad in (
            {"smooth_seconds": 61}, {"smooth_seconds": 1.5}, {"smooth_seconds": True}, {"smooth_seconds": "9"},
            {"catch_up_speed": 0.5}, {"quick_start": 1}, {"nope": 1}, {"teams": {"nfl": ["XXX"]}},
            {"teams": {"nfl": [["PIT"]]}}, {"teams": {"golf": []}}, {"default_preset": "slow"},
            {"language": "xx"}, {"language": ["en"]}, {"language": None}, {"hidden_services": ["blockbuster"]},
            {"hidden_services": "hulu"}, {"kids_youtube": "yes"}, {"screensaver": "yes"}, {"remote": "yes"}, {"hidden_services": [["hulu"]]},
        ):
            r = self.http.put("/api/settings", json={"changes": {"fast_seconds": 5, **bad}})
            self.assertEqual(r.status_code, 422, bad)
        self.assertEqual(self.http.get("/api/settings").json(), DEFAULTS)

    def test_language_is_english_until_changed_and_the_page_offers_every_one(self):
        self.assertEqual(self.http.get("/api/config").json()["settings"]["language"], "en")
        page = self.http.get("/settings").text
        for code, name in LANGUAGES.items():
            self.assertIn(f'<option value="{code}">{name}</option>', page)
        self.http.put("/api/settings", json={"changes": {"language": "es"}})
        self.assertEqual(self.http.get("/api/config").json()["settings"]["language"], "es")

    def test_the_app_and_the_page_get_every_sport_and_service(self):
        listed = self.http.get("/api/config").json()["sports"]
        self.assertEqual([s["key"] for s in listed], ["nfl", "ncaaf", "nba", "nhl", "mlb"])
        self.assertEqual({s["key"]: s["name"] for s in listed}, {k: s["name"] for k, s in self.http.get("/api/sports").json().items()})
        self.assertEqual(self.http.get("/api/services").json()["hulu"], "Hulu")
        self.assertEqual(self.http.get("/api/games/golf").status_code, 404)

    def test_teams_saved_before_there_were_more_sports_still_count(self):
        store = Store(os.path.join(self.tmp.name, "old.db"))
        with store._db() as con:
            con.execute("INSERT INTO settings (key, value) VALUES ('teams', '{\"nfl\": [\"CIN\"]}')")
        self.assertEqual(store.settings()["teams"], {**DEFAULTS["teams"], "nfl": ["CIN"]})

    def test_reset_keeps_language_teams_and_channels(self):
        self.http.put("/api/settings", json={"changes": {"language": "es", "fast_seconds": 5, "teams": {"nfl": ["CIN"]}, "hidden_services": ["max", "hulu"], "kids_youtube": True, "screensaver": False, "remote": False, "beta": True}})
        self.http.put("/api/channels/9", json={"shown": False})
        self.assertEqual(self.http.post("/api/settings/reset", json={"confirm": False}).status_code, 422)
        s = self.http.post("/api/settings/reset", json={"confirm": True}).json()
        self.assertEqual((s["fast_seconds"], s["teams"]["nfl"], s["language"]), (3, ["CIN"], "es"))
        self.assertEqual(s["hidden_services"], ["hulu", "max"])
        self.assertTrue(s["kids_youtube"])
        self.assertFalse(s["screensaver"])
        self.assertFalse(s["remote"])
        self.assertTrue(s["beta"])
        self.assertNotIn("9", self.numbers())

    def test_a_tmdb_key_is_tested_saved_and_never_shown(self):
        good, asked = "0123456789abcdef" * 2, []

        def tmdb(key, path, query):
            asked.append(key)
            if key != good:
                raise HTTPError(f"http://tmdb.test/?api_key={key}", 401, "Unauthorized", {}, None)
            return {"genres": [], "results": []}

        def app(**more):
            return TestClient(main.create_app(self.tmp.name, "http://manager.test", movie_pause=0, tmdb=tmdb, watch=0, **more))

        http = app()
        self.assertEqual(http.get("/api/tmdb").json(), {"set": False, "fixed": False})
        for key, words in (("eyJ" + "a" * 200, "shorter one"), ("abc", "32 letters"), ("f" * 32, "doesn't know that key")):
            reply = http.put("/api/tmdb", json={"key": key})
            self.assertEqual(reply.status_code, 422)
            self.assertIn(words, reply.json()["detail"])
        self.assertEqual(asked, ["f" * 32])
        self.assertFalse(http.get("/api/config").json()["like"])

        self.assertEqual(http.put("/api/tmdb", json={"key": f" {good}\n"}).json(), {"set": True, "fixed": False})
        self.assertTrue(http.get("/api/config").json()["like"])
        http.post("/api/settings/reset", json={"confirm": True})
        for path in ("/api/tmdb", "/api/settings", "/api/config"):
            self.assertNotIn(good, http.get(path).text)
        again = app()
        self.assertTrue(again.get("/api/config").json()["cast"])

        fixed = app(tmdb_key="e" * 32)
        self.assertEqual(fixed.get("/api/tmdb").json(), {"set": True, "fixed": True})
        self.assertEqual(fixed.put("/api/tmdb", json={"key": good}).status_code, 409)

    def test_channels_hide_and_preset(self):
        self.assertEqual(self.numbers(), ["9", "18.1", "72"])
        self.http.put("/api/channels/9", json={"shown": False})
        self.http.put("/api/channels/72", json={"preset": "FAST"})
        self.assertEqual(self.numbers(), ["18.1", "72"])
        self.assertEqual(self.http.get("/api/config").json()["channels"][1]["preset"], "FAST")
        self.http.put("/api/channels/72", json={"preset": None})
        self.assertIsNone(self.http.get("/api/config").json()["channels"][0]["preset"])
        self.assertEqual(self.http.put("/api/channels/72", json={"preset": "X"}).status_code, 422)
        self.assertEqual(self.http.put("/api/channels/72", json={"shown": None}).status_code, 422)
        self.assertEqual(len(self.http.get("/api/channels").json()["channels"]), 3)

    def test_manager_down_keeps_the_last_channel_list(self):
        self.assertEqual(len(self.numbers()), 3)
        self.rows = None
        body = self.client().get("/api/config").json()
        self.assertEqual((len(body["channels"]), body["manager_ok"]), (3, False))

    def test_a_manager_without_channels_is_fine(self):
        self.rows = []
        r = self.http.put("/api/source/manager", json={"address": "http://10.0.0.5:5102"})
        self.assertEqual(r.json(), {"address": "http://10.0.0.5:5102", "ok": True, "channels": 0})
        self.assertEqual(self.http.get("/api/source/manager").json(), r.json())
        body = self.client().get("/api/config").json()
        self.assertEqual((body["channels"], body["manager_ok"]), ([], True))

    def test_viewing_updates_one_row_and_ranks_the_worst_channel_first(self):
        def send(id, number, watched, stops):
            r = self.http.post("/api/sessions", json={
                "id": id, "number": number, "name": "n", "preset": "SMOOTH",
                "watched": watched, "stops": stops, "stopped": 0})
            self.assertEqual(r.status_code, 200)
        send("session-a", "9", 600, 0)
        send("session-a", "9", 3600, 1)
        send("session-b", "72", 1800, 4)
        h = self.http.get("/api/history").json()
        self.assertEqual([(r["number"], r["sessions"], r["stops_per_hour"]) for r in h], [("72", 1, 8.0), ("9", 1, 1.0)])

    def watched(self, number, name, stops, preset="BALANCED", feed=None, hours=1, days_ago=0):
        store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        id = f"session-{number}-{preset}-{feed}-{days_ago}"
        body = {"id": id, "number": number, "name": name, "preset": preset, "watched": hours * 3600, "stops": stops, "stopped": 0}
        r = self.http.post("/api/sessions", json=body if feed is None else {**body, "feed": feed})
        self.assertEqual(r.status_code, 200)
        with store._db() as con:
            con.execute("UPDATE sessions SET started = started - ? WHERE id = ?", (days_ago * 86400, id))

    def auto(self, number):
        return next(c.get("auto") for c in self.client().get("/api/config").json()["channels"] if c["number"] == number)

    def test_auto_changes_a_channel_that_keeps_stopping_and_forgets_it(self):
        first, other = self.client().get("/api/config").json()["channels"][:2]
        number, name = first["number"], main.clean_name(first["name"])
        self.watched(number, name, 1)                                  # the app before 0.56 sends no feed
        self.assertIsNone(self.auto(number))
        self.watched(number, name, 3, days_ago=1)
        self.assertEqual(self.auto(number), {"preset": "SMOOTH", "feed": 0})
        self.watched(number, name, 4, "SMOOTH", 0)
        self.assertEqual(self.auto(number), {"preset": "SMOOTH", "feed": 1})
        self.assertIsNone(self.auto(other["number"]))
        row, = self.http.get("/api/auto").json()
        self.assertEqual((row["key"], row["name"], row["feed"], row["stops"]), (number, name, 1, 8))

        self.http.put(f"/api/channels/{number}", json={"preset": "FAST"})      # a choice wins, and Auto keeps what it knows
        self.assertEqual(self.http.get("/api/auto").json(), [])
        self.http.put(f"/api/channels/{number}", json={"preset": None})
        self.assertEqual(len(self.http.get("/api/auto").json()), 1)

        self.assertEqual(self.http.delete(f"/api/auto/{number}").status_code, 200)
        self.assertIsNone(self.auto(number))
        self.assertEqual(self.http.get("/api/auto").json(), [])
        self.assertEqual(self.http.get("/api/history").json()[0]["stops"], 8)  # the list of stops stays

    def test_grades_go_to_the_tv_and_the_settings_page(self):
        first, other = self.client().get("/api/config").json()["channels"][:2]
        number = first["number"]
        self.watched(number, main.clean_name(first["name"]), 26, hours=104 / 60)
        self.watched("Game", "n", 20)
        for path in ("/api/config", "/api/channels"):
            rows = {c["number"]: c["grade"] for c in self.http.get(path).json()["channels"]}
            self.assertEqual(rows[number], {"level": "poor", "reason": "26 stops in 1 hour 44 minutes", "tip": None})
            self.assertIsNone(rows[other["number"]])
        self.assertIsNone(self.http.get("/api/channels").json()["notice"])
        self.http.put(f"/api/channels/{number}", json={"preset": "FAST"})
        self.assertIn("Try Auto", self.http.get("/api/channels").json()["channels"][0]["grade"]["tip"])
        self.http.delete(f"/api/auto/{number}")
        self.assertIsNone(self.http.get("/api/channels").json()["channels"][0]["grade"])

    def test_auto_leaves_the_antenna_and_games_alone(self):
        for number in ("ant:8.1", "Game"):
            self.watched(number, "n", 20)
        self.assertEqual(self.http.get("/api/auto").json(), [])

    def test_auto_does_not_blame_another_channel_with_the_same_number(self):
        number = self.client().get("/api/config").json()["channels"][0]["number"]
        self.watched(number, "Something else", 9)
        self.assertIsNone(self.auto(number))

    def test_setting_from_another_version_is_ignored(self):
        store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        with store._db() as con:
            con.execute("INSERT INTO settings VALUES ('gone', '1'), ('smooth_seconds', '999')")
        self.assertEqual(self.http.get("/api/settings").json(), DEFAULTS)

    def test_source_saves_only_an_address_that_works(self):
        put = lambda a: self.http.put("/api/source/manager", json={"address": a})
        self.assertEqual(self.http.get("/api/source/manager").json(), {"address": "http://manager.test", "ok": True, "channels": 3})
        for failure, words in ((OSError("x"), "Nothing answered"), (KeyError("x"), "isn\u2019t IPTV Manager"),
                               (HTTPError("u", 404, "m", {}, None), "isn\u2019t IPTV Manager")):
            self.rows = failure
            r = put("http://10.0.0.5:5102")
            self.assertEqual(r.status_code, 422)
            self.assertIn(words, r.json()["detail"])
        self.assertEqual(self.http.get("/api/config").json()["manager_url"], "http://manager.test")
        self.rows = LINEUP[:1]
        self.assertEqual(self.http.post("/api/source/manager/test", json={"address": "10.0.0.5:5102/"}).json(),
                         {"address": "http://10.0.0.5:5102", "channels": 1})
        self.assertEqual(self.http.get("/api/source/manager").json()["address"], "http://manager.test")
        self.assertEqual(put(" 10.0.0.5:5102/ ").json(), {"address": "http://10.0.0.5:5102", "ok": True, "channels": 1})
        self.assertEqual(self.numbers(), ["72"])
        self.http.post("/api/settings/reset", json={"confirm": True})
        self.assertEqual(self.client().get("/api/config").json()["manager_url"], "http://10.0.0.5:5102")

    def add_antenna(self):
        with mock.patch("nearby.tuners", return_value=4):
            r = self.http.put("/api/source/antenna", json={"address": "10.0.0.9"})
            want = {"address": "http://10.0.0.9", "ok": True, "channels": 3, "tuners": 4}
            self.assertEqual(r.json(), want)
            self.assertEqual(self.http.get("/api/source/antenna").json(), want)

    def test_antenna_is_optional_and_separate_from_iptv(self):
        self.assertEqual(self.http.get("/api/config").json()["antenna"], [])
        self.add_antenna()
        config = self.http.get("/api/config").json()
        self.assertEqual(config["antenna"][0], {
            "key": "ant:8.1", "number": "8.1", "name": "FOX", "url": "http://10.0.0.9:5004/auto/v8.1", "preset": None,
            "network": "Fox", "favorite": False, "image": None, "grade": None})
        self.assertEqual([c["number"] for c in config["antenna"]], ["8.1", "9", "19.1"])   # the locked one is gone
        self.http.put("/api/channels/ant:9", json={"shown": False})
        self.http.put("/api/channels/ant:8.1", json={"preset": "SMOOTH"})
        config = self.client().get("/api/config").json()
        self.assertEqual([(c["number"], c["preset"]) for c in config["antenna"]], [("8.1", "SMOOTH"), ("19.1", None)])
        self.assertEqual([c["number"] for c in config["channels"]], ["9", "18.1", "72"])   # IPTV 9 still shows

    def test_channel_pictures(self):
        self.rows = main.parse_lineup([
            {"GuideNumber": "87", "GuideName": "US: PBS TV HD", "ImageURL": "http://manager.test/logos/87.webp?v=1"},
            {"GuideNumber": "90", "GuideName": "US: OTHER", "ImageURL": "file:///etc/passwd"},
            {"GuideNumber": "93", "GuideName": "US: NONE"}])
        self.add_antenna()
        config = self.http.get("/api/config").json()
        self.assertEqual([c["image"] for c in config["channels"]], ["http://manager.test/logos/87.webp?v=1", None, None])
        self.assertEqual({c["number"]: c["image"] for c in config["antenna"]},
                         {"8.1": None, "9": "http://manager.test/logos/87.webp?v=1", "19.1": None})

    def test_antenna_pictures_come_from_the_hdhomerun_guide(self):
        images = lambda http: {c["number"]: c["image"] for c in http.get("/api/config").json()["antenna"]}
        self.http.get("/api/config")
        self.assertEqual(self.picture_asks, [])                            # no antenna, nothing to ask
        self.rows = main.parse_lineup([
            {"GuideNumber": "87", "GuideName": "PBS", "ImageURL": "http://manager.test/87.png"},
            {"GuideNumber": "88", "GuideName": "FOX", "ImageURL": "http://manager.test/88.png"}])
        self.guide = [{"GuideNumber": "8.1", "ImageURL": "https://pictures.test/fox.png"},
                      {"GuideNumber": "9", "ImageURL": "file:///etc/passwd"}, {"GuideNumber": "19.1"}]
        self.add_antenna()
        want = {"8.1": "https://pictures.test/fox.png", "9": "http://manager.test/87.png", "19.1": None}
        http = self.client()
        self.assertEqual(images(http), want)
        self.assertEqual(images(http), want)
        self.assertEqual(self.picture_asks, ["http://10.0.0.9"])           # asked once, then remembered
        self.guide = None
        self.assertEqual(images(self.client()), want)                      # an outage after a restart keeps them

    def test_antenna_down_keeps_the_list_and_an_empty_address_removes_it(self):
        self.add_antenna()
        self.stations = None
        http = self.client()
        self.assertEqual(len(http.get("/api/config").json()["antenna"]), 3)
        self.assertEqual(http.get("/api/source/antenna").json(), {"address": "http://10.0.0.9", "ok": False, "channels": 3, "tuners": None})
        self.assertEqual(http.put("/api/source/antenna", json={"address": "10.0.0.8"}).status_code, 422)
        self.assertEqual(http.put("/api/source/antenna", json={"address": ""}).json(), {"address": "", "ok": False, "channels": 0, "tuners": None})
        self.assertEqual(self.client().get("/api/config").json()["antenna"], [])
        self.assertEqual(http.get("/api/source/radio").status_code, 404)

    def test_station_network_is_guessed_or_chosen(self):
        self.add_antenna()
        networks = lambda: {c["number"]: c["network"] for c in self.http.get("/api/antenna").json()["channels"]}
        self.assertEqual(networks(), {"8.1": "Fox", "9": None, "19.1": None})
        self.http.put("/api/channels/ant:19.1", json={"network": "CBS"})
        self.http.put("/api/channels/ant:8.1", json={"network": "none"})
        self.assertEqual(networks(), {"8.1": None, "9": None, "19.1": "CBS"})
        self.http.put("/api/channels/ant:8.1", json={"network": None})
        self.assertEqual(networks()["8.1"], "Fox")
        self.assertEqual(self.http.put("/api/channels/ant:9", json={"network": "HBO"}).status_code, 422)

    def test_favorites_are_kept_for_both_kinds_of_channel(self):
        self.add_antenna()
        for key in ("72", "ant:9"):
            self.assertEqual(self.http.put(f"/api/channels/{key}", json={"favorite": True}).status_code, 200)
        self.http.put("/api/channels/72", json={"preset": "FAST"})           # another change leaves it alone
        config = self.http.get("/api/config").json()
        self.assertEqual([c["number"] for c in config["channels"] + config["antenna"] if c["favorite"]], ["72", "9"])
        self.http.put("/api/channels/72", json={"favorite": False})
        self.assertFalse(any(c["favorite"] for c in self.http.get("/api/config").json()["channels"]))

    def test_a_database_from_before_antennas_still_opens(self):
        with tempfile.TemporaryDirectory() as old:
            con = sqlite3.connect(os.path.join(old, "iptv-me.db"))
            con.execute("CREATE TABLE channels (number TEXT PRIMARY KEY, shown INTEGER NOT NULL DEFAULT 1, preset TEXT, position INTEGER)")
            con.execute("INSERT INTO channels VALUES ('9', 0, 'FAST', NULL)")
            con.commit(); con.close()
            choices = Store(os.path.join(old, "iptv-me.db")).channel_choices()
            self.assertEqual(choices["9"], {"shown": False, "preset": "FAST", "network": None})

    def test_bad_addresses_are_never_fetched(self):
        for bad in ("", "   ", "http://", "ftp://10.0.0.5", "file:///etc/passwd", "http://user:pass@10.0.0.5", "http://10.0.0.5:5102/x",
                    "http://10.0.0.5/?a=1", "http://10.0.0.5:99999", "http://a b", "http://[::1", "localhost:5102",
                    "http://127.0.0.1:5102", "http://host.docker.internal:5102", "javascript://alert"):
            for r in (self.http.put("/api/source/manager", json={"address": bad}), self.http.post("/api/source/manager/test", json={"address": bad})):
                self.assertEqual(r.status_code, 422, bad)
        self.assertEqual(self.asked, [])

    def test_starts_with_no_or_unusable_address(self):
        for first in ("", "http://localhost:5102"):
            http = self.client(first)
            self.assertEqual(http.get("/api/source/manager").json(), {"address": "", "ok": False, "channels": 0})
        self.assertEqual(self.asked, [])

    def test_names_match_the_tv_app(self):
        self.assertEqual(main.clean_name("US: MOTORTREND HD"), "MOTORTREND HD")
        self.assertEqual(main.clean_name("AT&T: FOX NEWS \u1d3f\u1d2c\u1d42"), "FOX NEWS")

    def test_page_and_health(self):
        self.assertIn("IPTV Me", self.http.get("/settings").text)
        self.assertEqual(self.http.get("/health").json()["ok"], True)


    def test_guide_joins_both_sources_and_outlives_an_outage(self):
        self.add_antenna()
        self.xml = {"manager": xmltv("72", (-1, 1, "Rides"), (1, 2, "Next"), (30, 31, "Too far off")),
                    "antenna": xmltv("8.1", (-1, 1, "News"))}
        self.http.put("/api/channels/9", json={"shown": False})
        titles = lambda http: {k: [s["title"] for s in v] for k, v in http.get("/api/guide").json()["channels"].items()}
        want = {"72": ["Rides", "Next"], "ant:8.1": ["News"]}
        http = self.client()
        self.assertEqual(titles(http), want)
        self.assertEqual(titles(http), want)
        self.assertEqual(sorted(self.guide_asks), [("antenna", "http://10.0.0.9"), ("manager", "http://manager.test")])
        self.xml = {}
        self.assertEqual(titles(self.client()), want)
        self.assertEqual(len(self.guide_asks), 2)                          # a restart doesn't ask again

    def test_guide_without_listings_is_empty_and_asks_once(self):
        self.assertEqual(self.http.get("/api/guide").json(), {"channels": {}})
        self.http.get("/api/guide")
        self.assertEqual(self.guide_asks, [("manager", "http://manager.test")])


if __name__ == "__main__":
    unittest.main()
