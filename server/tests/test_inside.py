import os
import sys
import tempfile
import unittest
from unittest import mock

from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import inside
import main

HOME, INSIDE = "http://192.168.1.10:5005", "http://iptv-manager:5005"


class InsideTest(unittest.TestCase):
    """Both apps on one computer: this server goes around the firewall, and the TV never knows."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.addCleanup(inside.use, "", "")
        self.asked = []

    def client(self):
        return TestClient(main.create_app(self.tmp.name, "", fetch=self.fetch))

    def fetch(self, base):
        url = inside.reach(base + "/lineup.json")
        self.asked.append(url)
        if not url.startswith(INSIDE):
            raise OSError("the firewall")
        return []

    def test_the_tv_keeps_the_home_address(self):
        http = self.client()
        self.assertEqual(http.put("/api/source/manager", json={"address": HOME}).status_code, 422)
        self.assertEqual(http.put("/api/source/manager", json={"address": HOME, "inside": INSIDE}).status_code, 200)
        self.assertEqual(http.get("/api/source/manager").json()["address"], HOME)
        self.assertNotIn("iptv-manager:5005", http.get("/api/config").text)
        self.assertEqual(self.asked[-1], INSIDE + "/lineup.json")

    def test_it_survives_a_restart_and_a_reset(self):
        self.client().put("/api/source/manager", json={"address": HOME, "inside": INSIDE})
        inside.use("", "")
        self.client()
        self.assertEqual(inside.reach(HOME + "/auto/v5"), INSIDE + "/auto/v5")

    def test_only_that_exact_address_changes(self):
        inside.use(HOME, INSIDE)
        self.assertEqual(inside.reach(HOME), INSIDE)
        for other in ("http://192.168.1.10:50055/x", "http://192.168.1.11:5005/x", "https://picture.test/?u=" + HOME + "/x"):
            self.assertEqual(inside.reach(other), other)

    def test_the_antenna_has_no_inside_address(self):
        with mock.patch("nearby.tuners", return_value=None):
            self.client().put("/api/source/antenna", json={"address": "http://10.0.0.9", "inside": INSIDE})
        self.assertEqual(inside.reach("http://10.0.0.9/discover.json"), "http://10.0.0.9/discover.json")

    def test_every_request_to_iptv_manager_uses_it(self):
        inside.use(HOME, INSIDE)
        import adding, finding, games, movies, series, streaming, watching
        calls = [
            lambda: adding.fetch_channels(HOME, "news", "en"), lambda: adding.fetch_current(HOME, []),
            lambda: adding.fetch_kept_guide(HOME, []), lambda: finding.fetch_found(HOME, "movies", "x", "en"),
            lambda: movies.fetch_movies(HOME), lambda: movies.fetch_movie(HOME, 1), lambda: movies.pick_title(HOME, "movies", 1, True),
            lambda: series.fetch_series_list(HOME), lambda: series.fetch_series(HOME, 1), lambda: streaming.find_titles(HOME, [], "en"),
            lambda: watching.read_part(HOME + "/x", 0, 5), lambda: watching.read_room(HOME),
            lambda: games.fetch_search(HOME, "news"),
            lambda: main.get_lineup(HOME), lambda: main.fetch_manager_guide(HOME)]
        for number, call in enumerate(calls):
            with self.subTest(number), mock.patch("urllib.request.urlopen", side_effect=OSError) as asked:
                with self.assertRaises(OSError):
                    call()
                what = asked.call_args.args[0]
                self.assertTrue(getattr(what, "full_url", what).startswith(INSIDE + "/"))


if __name__ == "__main__":
    unittest.main()
