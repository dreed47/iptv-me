import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from urllib.error import HTTPError

from fastapi.testclient import TestClient

import main
from store import DEFAULTS, Store

LINEUP = [{"number": n, "name": f"Ch {n}"} for n in ("72", "9", "18.1")]


class ServerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.rows = LINEUP
        self.asked = []
        self.http = self.client()

    def client(self, address="http://manager.test"):
        return TestClient(main.create_app(self.tmp.name, address, fetch=self.fetch))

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
        self.assertEqual((saved["default_preset"], saved["teams"]), ("FAST", {"nfl": ["PIT", "CIN"]}))

    def test_bad_settings_change_nothing(self):
        for bad in (
            {"smooth_seconds": 61}, {"smooth_seconds": 1.5}, {"smooth_seconds": True}, {"smooth_seconds": "9"},
            {"catch_up_speed": 0.5}, {"quick_start": 1}, {"nope": 1}, {"teams": {"nfl": ["XXX"]}},
            {"teams": {"nfl": [["PIT"]]}}, {"teams": {"golf": []}}, {"default_preset": "slow"},
        ):
            r = self.http.put("/api/settings", json={"changes": {"fast_seconds": 5, **bad}})
            self.assertEqual(r.status_code, 422, bad)
        self.assertEqual(self.http.get("/api/settings").json(), DEFAULTS)

    def test_reset_keeps_teams_and_channels(self):
        self.http.put("/api/settings", json={"changes": {"fast_seconds": 5, "teams": {"nfl": ["CIN"]}}})
        self.http.put("/api/channels/9", json={"shown": False})
        self.assertEqual(self.http.post("/api/settings/reset", json={"confirm": False}).status_code, 422)
        s = self.http.post("/api/settings/reset", json={"confirm": True}).json()
        self.assertEqual((s["fast_seconds"], s["teams"]), (3, {"nfl": ["CIN"]}))
        self.assertNotIn("9", self.numbers())

    def test_channels_hide_order_and_preset(self):
        self.assertEqual(self.numbers(), ["9", "18.1", "72"])
        self.http.put("/api/channels/order", json={"numbers": ["72"]})
        self.http.put("/api/channels/9", json={"shown": False})
        self.http.put("/api/channels/72", json={"preset": "FAST"})
        self.assertEqual(self.numbers(), ["72", "18.1"])
        self.assertEqual(self.http.get("/api/config").json()["channels"][0]["preset"], "FAST")
        self.http.put("/api/channels/72", json={"preset": None})
        self.assertIsNone(self.http.get("/api/config").json()["channels"][0]["preset"])
        self.assertEqual(self.http.put("/api/channels/72", json={"preset": "X"}).status_code, 422)
        self.assertEqual(self.http.put("/api/channels/72", json={"shown": None}).status_code, 422)
        self.assertEqual(len(self.http.get("/api/channels").json()["channels"]), 3)

    def test_manager_down_or_empty_keeps_the_last_channel_list(self):
        self.assertEqual(len(self.numbers()), 3)
        for rows in (None, []):
            self.rows = rows
            body = self.client().get("/api/config").json()
            self.assertEqual((len(body["channels"]), body["manager_ok"]), (3, False))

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

    def test_setting_from_another_version_is_ignored(self):
        store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        with store._db() as con:
            con.execute("INSERT INTO settings VALUES ('gone', '1'), ('smooth_seconds', '999')")
        self.assertEqual(self.http.get("/api/settings").json(), DEFAULTS)

    def test_source_saves_only_an_address_that_works(self):
        put = lambda a: self.http.put("/api/source", json={"address": a})
        self.assertEqual(self.http.get("/api/source").json(), {"address": "http://manager.test", "ok": True, "channels": 3})
        for failure, words in ((OSError("x"), "Nothing answered"), (KeyError("x"), "isn\u2019t IPTV Manager"),
                               (HTTPError("u", 404, "m", {}, None), "isn\u2019t IPTV Manager"), ([], "empty")):
            self.rows = failure
            r = put("http://10.0.0.5:5102")
            self.assertEqual(r.status_code, 422)
            self.assertIn(words, r.json()["detail"])
        self.assertEqual(self.http.get("/api/config").json()["manager_url"], "http://manager.test")
        self.rows = LINEUP[:1]
        self.assertEqual(self.http.post("/api/source/test", json={"address": "10.0.0.5:5102/"}).json(),
                         {"address": "http://10.0.0.5:5102", "channels": 1})
        self.assertEqual(self.http.get("/api/source").json()["address"], "http://manager.test")
        self.assertEqual(put(" 10.0.0.5:5102/ ").json(), {"address": "http://10.0.0.5:5102", "ok": True, "channels": 1})
        self.assertEqual(self.numbers(), ["72"])
        self.http.post("/api/settings/reset", json={"confirm": True})
        self.assertEqual(self.client().get("/api/config").json()["manager_url"], "http://10.0.0.5:5102")

    def test_bad_addresses_are_never_fetched(self):
        for bad in ("", "   ", "http://", "ftp://10.0.0.5", "file:///etc/passwd", "http://user:pass@10.0.0.5", "http://10.0.0.5:5102/x",
                    "http://10.0.0.5/?a=1", "http://10.0.0.5:99999", "http://a b", "http://[::1", "localhost:5102",
                    "http://127.0.0.1:5102", "http://host.docker.internal:5102", "javascript://alert"):
            for r in (self.http.put("/api/source", json={"address": bad}), self.http.post("/api/source/test", json={"address": bad})):
                self.assertEqual(r.status_code, 422, bad)
        self.assertEqual(self.asked, [])

    def test_starts_with_no_or_unusable_address(self):
        for first in ("", "http://localhost:5102"):
            http = self.client(first)
            self.assertEqual(http.get("/api/source").json(), {"address": "", "ok": False, "channels": 0})
        self.assertEqual(self.asked, [])

    def test_names_match_the_tv_app(self):
        self.assertEqual(main.clean_name("US: MOTORTREND HD"), "MOTORTREND HD")
        self.assertEqual(main.clean_name("AT&T: FOX NEWS \u1d3f\u1d2c\u1d42"), "FOX NEWS")

    def test_page_and_health(self):
        self.assertIn("IPTV Me", self.http.get("/").text)
        self.assertEqual(self.http.get("/health").json(), {"ok": True})


if __name__ == "__main__":
    unittest.main()
