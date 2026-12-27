import os
import sys
import tempfile
import time
import unittest
import urllib.error

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from fastapi.testclient import TestClient

PICKED = [
    {"id": "11", "title": "Scrub Nurses", "year": "2001", "is_4k": False, "added": "2026-12-01T00:00:00Z"},
    {"id": "12", "title": "Aardvark Tales", "year": None, "is_4k": False, "added": "2026-12-02T00:00:00Z"},
]


def episode(season, number):
    return {"id": f"{season}0{number}", "season": season, "number": number, "name": f"Part {number}", "plot": "",
            "seconds": 1200, "aired": "", "picture": ""}


EPISODES = [episode(1, 1), episode(1, 2), episode(2, 1), episode(2, 2), episode(0, 1), episode(0, 2)]


class SeriesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)     # details may still be saving
        self.addCleanup(self.tmp.cleanup)
        self.picked, self.asked, self.broken = PICKED, [], {}
        self.http = self.client()

    def client(self):
        return TestClient(main.create_app(self.tmp.name, "http://manager.test", movie_pause=0,
                                          series_list=self.series_list, series=self.series))

    def series_list(self, base):
        if self.picked is None:
            raise OSError("down")
        return self.picked

    def series(self, base, number):
        self.asked.append(number)
        if number in self.broken:
            raise self.broken[number]
        return {"id": number, "plot": "Plot " + number, "genres": ["Sci-Fi & Fantasy", "sci-fi"], "rating": "8",
                "poster": "", "backdrop": "", "unknown": "dropped", "episodes": EPISODES}

    def loaded(self):
        for _ in range(200):
            reply = self.http.get("/api/series").json()
            if not reply["loading"]:
                return {s["id"]: s for s in reply["series"]}
            time.sleep(0.01)
        self.fail("details never finished loading")

    def one(self, number="11"):
        return self.http.get(f"/api/series/{number}").json()

    def place(self, number, position, length=1200):
        time.sleep(0.002)       # the order of these matters
        return self.http.put(f"/api/series/11/episodes/{number}/place", json={"position": position, "length": length}).status_code

    def mark(self, number, watched):
        time.sleep(0.002)
        return self.http.put(f"/api/series/11/episodes/{number}/watched", json={"watched": watched}).status_code

    def next(self):
        coming = self.one()["next"]
        return coming and (coming["id"], coming["position"])

    def test_list_has_details_but_not_every_episode(self):
        rows = self.loaded()
        self.assertEqual([r["title"] for r in rows.values()], ["Aardvark Tales", "Scrub Nurses"])
        row = rows["11"]
        self.assertEqual((row["plot"], row["seasons"], row["episode_count"], row["watched"]), ("Plot 11", 2, 6, 0))
        self.assertEqual(row["genres"], ["Sci-Fi & Fantasy", "Science Fiction"])
        self.assertEqual(row["next"]["id"], "101")
        self.assertNotIn("episodes", row)
        self.assertNotIn("unknown", row)

    def test_details_are_asked_for_once(self):
        self.loaded()
        self.one()
        self.http = self.client()
        self.loaded()
        self.assertEqual(sorted(self.asked), ["11", "12"])

    def test_opening_a_series_before_its_details_arrive(self):
        self.broken = {"12": urllib.error.HTTPError("", 502, "", {}, None), "11": OSError("away")}
        self.loaded()
        self.assertEqual(self.one()["episodes"], [])
        self.broken = {}
        self.assertEqual([e["id"] for e in self.one()["episodes"]], [e["id"] for e in EPISODES])

    def test_a_failure_keeps_the_episodes_saved_earlier(self):
        from store import Store
        self.loaded()
        store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        store.save_details("series", "11", None)
        self.assertEqual(len(self.one()["episodes"]), 6)
        self.picked = None
        self.http = self.client()
        reply = self.http.get("/api/series").json()
        self.assertEqual((reply["ok"], len(reply["series"])), (False, 2))

    def test_resume_then_the_next_episode(self):
        self.assertEqual(self.place("101", 30), 200)        # opened by mistake
        self.assertEqual((self.next(), self.one()["watched"]), (("101", 0), 0))
        self.place("101", 600)
        self.assertEqual(self.next(), ("101", 600))
        self.assertGreater(self.loaded()["11"]["watched"], 0)
        self.place("101", 1150)
        self.assertEqual(self.next(), ("102", 0))
        self.assertTrue(self.one()["episodes"][0]["watched"])
        self.place("102", 1200)
        self.assertEqual(self.next(), ("201", 0))

    def test_starting_over_forgets_the_place(self):
        self.place("101", 600)
        self.place("101", 10)
        self.assertEqual(self.next(), ("101", 0))
        self.assertGreater(self.one()["watched"], 0)

    def test_the_end_leaves_continue_watching(self):
        self.place("202", 1200)     # the specials don't follow the last season
        self.assertEqual((self.next(), self.one()["watched"]), (None, 0))
        self.place("001", 1200)
        self.assertEqual(self.next(), ("002", 0))

    def test_skips_episodes_watched_earlier(self):
        self.mark("102", True)
        self.place("101", 1200)
        self.assertEqual(self.next(), ("201", 0))

    def test_watching_again(self):
        for number in ("101", "102", "201", "202"):
            self.mark(number, True)
        self.place("101", 600)
        self.assertEqual(self.next(), ("101", 600))
        self.assertTrue(self.one()["episodes"][0]["watched"])
        self.place("101", 1200)
        self.assertEqual(self.next(), ("102", 0))

    def test_marking_by_hand(self):
        self.place("101", 600)
        self.mark("101", True)
        self.assertEqual(self.next(), ("102", 0))
        self.mark("101", False)
        first = self.one()["episodes"][0]
        self.assertEqual((first["watched"], first["position"], self.next()), (False, 0, ("101", 0)))

    def test_unknown_numbers(self):
        self.assertEqual(self.http.get("/api/series/999").status_code, 404)
        self.assertEqual(self.place("x", 5), 404)
        self.assertEqual(self.mark("1" * 16, True), 404)
        self.assertEqual(self.place("101", 5, 0), 422)


if __name__ == "__main__":
    unittest.main()
