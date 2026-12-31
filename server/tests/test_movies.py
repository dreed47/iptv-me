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
    {"id": "71", "title": "The Swimmers", "year": "1989", "is_4k": False, "added": "2026-12-01T00:00:00Z"},
    {"id": "72", "title": "Aardvark", "year": "1992", "is_4k": True, "added": "2026-12-02T00:00:00Z"},
]


class MoviesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)     # details may still be saving
        self.addCleanup(self.tmp.cleanup)
        self.picked, self.asked, self.broken = PICKED, [], {}
        self.refreshed = None
        self.http = self.client()

    def client(self):
        app = main.create_app(self.tmp.name, "http://manager.test", movies=self.movies, movie=self.movie, movie_pause=0)
        return TestClient(app)

    def movies(self, base):
        if self.picked is None:
            raise OSError("down")
        return {"movies": self.picked, "refreshed": self.refreshed}

    def movie(self, base, number):
        self.asked.append(number)
        if number in self.broken:
            raise self.broken[number]
        return {"id": number, "plot": "Plot " + number, "genres": ["Sci-Fi", "drama", "Drama"], "seconds": 6000,
                "rating": "7", "poster": "http://pictures.test/p.jpg", "backdrop": "", "unknown": "dropped"}

    def get(self, http=None):
        return (http or self.http).get("/api/movies").json()

    def loaded(self):
        for _ in range(200):
            reply = self.get()
            if not reply["loading"]:
                return {m["id"]: m for m in reply["movies"]}
            time.sleep(0.01)
        self.fail("details never finished loading")

    def place(self, number, position, length=6000):
        return self.http.put(f"/api/movies/{number}/place", json={"position": position, "length": length}).status_code

    def test_untidy_provider_names_and_lengths(self):
        from movies import tidy_genres, tidy_seconds, tidy_title
        for given, wanted in {
            ("100.The.Apartment.1960", None): ("The Apartment", "1960"),
            ("21. It's a Wonderful Life", "1946"): ("It's a Wonderful Life", "1946"),
            ("12 Angry Men", "1957"): ("12 Angry Men", "1957"),
            ("1917", "2019"): ("1917", "2019"),
            ("2.0", "2018"): ("2.0", "2018"),
            ("The Pitt (US)", "2025"): ("The Pitt", "2025"),
            ("4K-A+ - Stick", "2025"): ("Stick", "2025"),
            ("4Kids - The Movie", "2005"): ("4Kids - The Movie", "2005"),
            ("The Artist (Uncut)", "2011"): ("The Artist (Uncut)", "2011"),
            ("Mr. Popper's Penguins", None): ("Mr. Popper's Penguins", None),
        }.items():
            self.assertEqual(tidy_title(*given), wanted)
        self.assertEqual([tidy_seconds(n) for n in (0, 125, 1380)], [0, 7500, 1380])
        self.assertEqual(tidy_genres(["Tv Movie"]), ["TV Movie"])

    def test_a_4k_copy_gives_way_to_a_regular_one(self):
        def copy(number, year, is_4k):
            return {"id": number, "title": "Aardvark", "year": year, "is_4k": is_4k, "added": ""}
        self.picked = [copy("1", "1992", True), copy("2", "1992", False), copy("3", "2010", True), copy("4", None, True)]
        self.assertEqual(sorted(self.loaded()), ["2", "3", "4"])

    def test_details_load_once_in_the_background(self):
        first = self.get()
        self.assertEqual([m["title"] for m in first["movies"]], ["Aardvark", "The Swimmers"])
        movies = self.loaded()
        self.assertEqual((movies["71"]["plot"], movies["71"]["genres"]), ("Plot 71", ["Science Fiction", "Drama"]))
        self.assertNotIn("unknown", movies["71"])
        self.loaded()
        self.assertEqual(self.asked, ["71", "72"])

    def test_one_movie_without_details_does_not_stop_the_rest(self):
        self.broken["71"] = urllib.error.HTTPError("http://manager.test", 502, "no", {}, None)
        movies = self.loaded()
        self.assertEqual((movies["71"]["plot"], movies["72"]["plot"]), ("", "Plot 72"))
        self.assertEqual(self.asked, ["71", "72"])

    def test_list_survives_an_outage(self):
        self.loaded()
        self.picked = None
        reply = self.get(self.client())
        self.assertEqual((len(reply["movies"]), reply["ok"]), (2, False))
        self.assertEqual(reply["movies"][1]["plot"], "Plot 71")

    def test_a_half_watched_movie_can_resume_until_the_credits(self):
        for position, expected in ((30, 0), (3000, 3000), (5800, 0)):
            self.assertEqual(self.place("71", position), 200)
            movie = self.loaded()["71"]
            self.assertEqual((movie["position"], bool(movie["watched"])), (expected, bool(expected)))
        self.assertEqual(self.loaded()["72"]["position"], 0)

    def test_a_movie_put_away_returns_when_it_is_played_again(self):
        away = "/api/movies/71/put-away"
        shown = lambda: bool(self.loaded()["71"]["watched"])
        self.place("71", 3000)
        self.assertEqual((self.http.put(away).status_code, shown()), (200, False))
        self.assertEqual(self.loaded()["71"]["position"], 3000)         # the place stays
        self.assertFalse(self.http.get("/api/movies/71").json()["watched"])
        self.assertEqual((self.http.delete(away).status_code, shown()), (200, True))
        self.http.put(away)
        time.sleep(0.002)
        self.place("71", 3100)
        self.assertTrue(shown())
        self.assertEqual(self.http.put("/api/movies/abc/put-away").status_code, 404)

    def test_places_outlive_a_restart(self):
        self.place("72", 1200)
        self.assertEqual({m["id"]: m["position"] for m in self.get(self.client())["movies"]}, {"71": 0, "72": 1200})

    def test_bad_places_are_refused(self):
        self.assertEqual([self.place("abc", 5), self.place("1" * 13, 5)], [404, 404])
        self.assertEqual([self.place("71", -1), self.place("71", 5, 0)], [422, 422])

    def test_refresh_asks_again_only_for_failed_movies(self):
        self.broken = {PICKED[0]["id"]: urllib.error.HTTPError("", 502, "", {}, None)}
        self.loaded()
        self.asked, self.broken = [], {}
        time.sleep(0.002)
        self.refreshed = time.time()
        self.http = self.client()
        self.loaded()
        self.assertEqual(self.asked, [PICKED[0]["id"]])


if __name__ == "__main__":
    unittest.main()
