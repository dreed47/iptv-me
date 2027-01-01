import os
import sys
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import finding
import main
from fastapi.testclient import TestClient


def copy(number, title, year="2020", **more):
    return {"id": number, "title": title, "year": year, "country": None, "is_4k": False, "id_4k": None,
            "picked": False, "poster": "", **more}


class FindingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)     # details may still be saving
        self.addCleanup(self.tmp.cleanup)
        self.asked, self.details, self.broken = [], [], None
        app = main.create_app(
            self.tmp.name, "http://manager.test", movie_pause=0, found=self.found,
            movies=lambda base: {"movies": [{"id": "1", "title": "Mine", "year": "1999", "is_4k": False, "added": ""}]},
            series_list=lambda base: {"series": []}, movie=self.movie,
            series=lambda base, number: {"id": number, "episodes": [
                {"id": "501", "season": 1, "number": 1, "name": "One", "seconds": 3000}]},
        )
        self.client = TestClient(app)

    def found(self, base, kind, text, language):
        if self.broken:
            raise self.broken
        self.asked.append((base, kind, text, language))
        if kind == "series":
            return [copy("7", "A Show (US)", None)]
        return [copy("1", "Mine", "1999"), copy("2", "21. Other's Film", id_4k="92", poster="http://pictures.test/2.jpg")]

    def movie(self, base, number):
        self.details.append(number)
        return {"id": number, "seconds": 6000, "plot": "" if number == "2" else "Plot", "genres": ["sport"]}

    def search(self, kind, text):
        return self.client.get("/api/search", params={"kind": kind, "q": text})

    def test_finds_picked_and_other_titles(self):
        mine, other = self.search("movie", "  some   words ").json()["titles"]
        self.assertEqual(self.asked, [("http://manager.test", "movie", "some words", "en")])
        self.assertEqual((mine["id"], mine["picked"]), ("1", True))
        self.assertEqual((other["title"], other["picked"], other["id_4k"], other["position"]), ("Other's Film", False, "92", 0))
        self.assertEqual(other["poster"], "http://pictures.test/2.jpg")

    def test_uses_the_chosen_language(self):
        self.client.put("/api/settings", json={"changes": {"language": "es"}})
        self.search("movie", "film")
        self.assertEqual(self.asked[0][3], "es")

    def test_short_words_and_odd_kinds_ask_nothing(self):
        self.assertEqual(self.search("movie", " a ").json(), {"titles": []})
        self.assertEqual(self.search("live", "film").status_code, 422)
        self.assertEqual(self.asked, [])

    def test_a_found_movie_opens_with_details_and_keeps_its_place(self):
        self.assertEqual(self.client.get("/api/movies/2").status_code, 404)
        self.search("movie", "film")
        for _ in range(2):
            film = self.client.get("/api/movies/2").json()
        self.assertEqual((film["title"], film["seconds"], film["genres"], film["picked"]), ("Other's Film", 6000, ["Sports"], False))
        self.assertEqual(self.details.count("2"), 1)        # an empty plot is not a reason to ask again
        self.client.put("/api/movies/2/place", json={"position": 900, "length": 6000})
        listed = {m["id"]: m for m in self.client.get("/api/movies").json()["movies"]}
        self.assertEqual((listed["2"]["position"], listed["2"]["picked"]), (900, False))
        self.assertEqual(self.search("movie", "film").json()["titles"][1]["position"], 900)
        self.assertEqual(self.client.get("/api/movies/1").json()["picked"], True)
        self.assertEqual(self.client.get("/api/movies/x").status_code, 404)

    def test_a_found_series_opens_with_its_episodes(self):
        self.assertEqual(self.search("series", "show").json()["titles"][0]["title"], "A Show")
        show = self.client.get("/api/series/7").json()
        self.assertEqual((show["picked"], [ep["id"] for ep in show["episodes"]]), (False, ["501"]))

    def test_says_when_the_manager_does_not_answer(self):
        self.broken = OSError("away")
        self.assertEqual(self.search("movie", "film").status_code, 502)

    def test_only_the_newest_search_waits(self):
        started, go_on = threading.Event(), threading.Event()
        plain = self.found

        def slow(base, kind, text, language):
            started.set()
            go_on.wait(20)
            return plain(base, kind, text, language)

        newest = finding.Newest()
        finder = finding.Finder(main.Store(os.path.join(self.tmp.name, "other.db")), slow)

        def search(text, kind="movie"):
            try:
                with newest.turn(("tv", 1, kind)):
                    return len(finder.search("http://manager.test", kind, text))
            except finding.Replaced:
                return "replaced"

        with ThreadPoolExecutor(5) as pool:
            jobs = [pool.submit(search, "st")]
            started.wait(20)
            for text in ("ste", "stee", "steel"):
                before = newest.waiting.get(("tv", 1, "movie"))
                jobs.append(pool.submit(search, text))
                while newest.waiting.get(("tv", 1, "movie")) is before:
                    time.sleep(0.01)
            self.assertEqual([j.result(20) for j in jobs[1:3]], ["replaced", "replaced"])      # at once, before the first ends
            other = pool.submit(search, "steel", "series")      # another kind doesn't wait for this one
            go_on.set()
            self.assertEqual((jobs[0].result(20), jobs[3].result(20), other.result(20)), (2, 2, 1))
        self.assertEqual(sorted(a[1:3] for a in self.asked), [("movie", "st"), ("movie", "steel"), ("series", "steel")])
        self.assertEqual((newest.busy, newest.waiting), (set(), {}))

    def test_a_failed_search_lets_the_next_one_in(self):
        self.broken = OSError("away")
        self.assertEqual(self.search("movie", "film").status_code, 502)
        self.broken = None
        self.assertEqual(self.search("movie", "film").status_code, 200)

    def test_remembers_only_so_many(self):
        finder = finding.Finder(main.Store(os.path.join(self.tmp.name, "other.db")),
                                lambda base, kind, text, language: [copy(text + str(n), "Film") for n in range(600)])
        finder.search("http://manager.test", "movie", "11")
        finder.search("http://manager.test", "movie", "22")
        self.assertEqual(len(finder.found), finding.KEEP)
        self.assertIsNone(finder.title("movie", "110"))
        self.assertIsNotNone(finder.title("movie", "22599"))


if __name__ == "__main__":
    unittest.main()
