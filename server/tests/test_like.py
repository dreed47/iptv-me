"""Titles like this one, the row "Because you watched", and the text size of a profile."""

import os
import sqlite3
import sys
import tempfile
import time
import unittest
import urllib.error

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from fastapi.testclient import TestClient
from store import Store

KEY = "not-a-real-key"


def item(number, title, **more):
    return {"id": number, "title": title, "release_date": "2010-05-01", "genre_ids": [], "overview": "Plot", **more}


class LikeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)     # details may still be saving
        self.addCleanup(self.tmp.cleanup)
        self.broken = self.find_broken = None
        self.asked = []
        self.lines = [{"id": "501", "season": 1, "number": 1, "name": "One", "seconds": 3000}]
        self.answers = {
            "search/movie": {"results": [{"id": 8, "title": "Film A", "release_date": "2020-01-01"}]},
            "movie/8/recommendations": {"results": [
                item(8, "Film A"), item(50, "Like One"), item(51, "Not Here"), item(52, "Secret", adult=True),
                item(53, "Like Two"), item(54, "Talk", genre_ids=[10767]), item(55, "Like Three")]},
            "search/tv": {"results": [{"id": 9, "name": "Show A", "first_air_date": "2015-01-01"}]},
            "tv/9/recommendations": {"results": [
                {"id": n, "name": name, "first_air_date": "2016-01-01"} for n, name in ((60, "Show One"), (61, "Show Two"), (62, "Show Three"))]},
        }
        self.numbers = {"Film A": "11", "Like One": "71", "Like Two": "72", "Like Three": "73", "Secret": "99", "Talk": "98",
                        "Show One": "81", "Show Two": "82", "Show Three": "83"}
        self.client = self.make(KEY)

    def make(self, key):
        return TestClient(main.create_app(
            self.tmp.name, "http://manager.test", movie_pause=0,
            movies=lambda base: {"movies": [{"id": "11", "title": "Film A", "year": "2020", "is_4k": False, "added": ""}]},
            series_list=lambda base: {"series": [{"id": "21", "title": "Show A", "year": "2015", "is_4k": False, "added": ""}]},
            movie=lambda base, number: {"id": number, "seconds": 6000, "plot": "Plot"},
            series=lambda base, number: {"id": number, "episodes": self.lines},
            tmdb_key=key, tmdb=self.tmdb, find=self.find))

    def tmdb(self, key, path, query):
        self.asked.append(path)
        if self.broken:
            raise self.broken
        if path not in self.answers or query.get("page", 1) != 1:
            raise urllib.error.HTTPError("http://tmdb.test", 404, "No", {}, None)
        return self.answers[path]

    def find(self, base, titles, language):
        if self.find_broken:
            raise self.find_broken
        return [{"id": self.numbers[t["title"]], "is_4k": False, "id_4k": None} if t["title"] in self.numbers else None for t in titles]

    def like(self, path):
        reply = self.client.get(path)
        self.assertEqual(reply.status_code, 200, reply.text)
        return [t["title"] for t in reply.json()["titles"]]

    def first_row(self, person=""):
        """The home screen asks again while a row is on its way."""
        for _ in range(200):
            reply = self.client.get(f"/api/streaming{person}").json()
            if reply["rows"]:
                return reply["rows"][0]
            time.sleep(0.01)
        return None

    def test_only_titles_the_provider_has(self):
        self.assertEqual(self.like("/api/like/movie/11"), ["Like One", "Like Two", "Like Three"])
        self.assertEqual(self.like("/api/like/series/21"), ["Show One", "Show Two", "Show Three"])

    def test_one_can_be_opened(self):
        self.assertEqual(self.client.get("/api/movies/71").status_code, 404)
        self.like("/api/like/movie/11")
        self.assertEqual(self.client.get("/api/movies/71").json()["title"], "Like One")

    def test_kids_see_only_their_own_titles(self):
        kid = self.client.post("/api/people", json={"name": "Kid", "kids": True}).json()["id"]
        self.assertEqual(self.client.get(f"/api/like/movie/11?person={kid}").status_code, 404)
        for number in ("11", "72"):
            self.client.put(f"/api/kids/movie/{number}", json={"allowed": True, "name": "Film"})
        self.assertEqual(self.like(f"/api/like/movie/11?person={kid}"), ["Like Two"])

    def test_problems(self):
        self.assertEqual(self.client.get("/api/like/movie/12").status_code, 404)
        self.assertEqual(self.client.get("/api/like/live/11").status_code, 422)
        self.find_broken = OSError("no")
        with self.assertLogs("uvicorn.error", "WARNING"):
            self.assertEqual(self.client.get("/api/like/movie/11").status_code, 502)
        self.assertTrue(self.client.get("/api/config").json()["like"])
        self.assertEqual("normal", self.client.get("/api/config").json()["text"])
        plain = self.make("")
        self.assertFalse(plain.get("/api/config").json()["like"])
        self.assertEqual(plain.get("/api/like/movie/11").status_code, 404)

    def test_episodes_get_the_words_the_provider_lacks(self):
        self.lines = [
            {"id": "501", "season": 1, "number": 1, "name": "One", "plot": "Ours", "seconds": 3000},
            {"id": "502", "season": 1, "number": 2, "name": "Episode 2", "seconds": 3000},
            {"id": "503", "season": 1, "number": 3, "name": "Three", "seconds": 3000},
            {"id": "504", "season": 1, "number": 4, "name": "", "seconds": 3000}]
        self.answers["tv/9"] = {"season/1": {"episodes": [
            {"episode_number": n, "name": name, "overview": f"Plot {n}", "still_path": f"/{n}.jpg"}
            for n, name in ((1, "Uno"), (2, "The Trip"), (3, "Tres"))]}}
        show = self.client.get("/api/series/21").json()
        self.assertEqual([(e["name"], e.get("plot", "")) for e in show["episodes"]],
                         [("One", "Ours"), ("The Trip", "Plot 2"), ("Three", "Plot 3"), ("", "")])
        self.assertTrue(show["episodes"][1]["picture"].endswith("/2.jpg"))
        asked = len(self.asked)
        self.client.get("/api/series/21")
        self.assertEqual(len(self.asked), asked)

    def test_a_series_tells_the_size_of_its_seasons(self):
        self.answers["tv/9"] = {
            "seasons": [{"season_number": n, "episode_count": count} for n, count in ((0, 30), (1, 10), (2, 8), (3, 6))],
            "last_episode_to_air": {"season_number": 2, "episode_number": 5}}
        self.assertEqual(self.client.get("/api/series/21").json()["sizes"], [
            {"season": 1, "total": 10, "aired": 10}, {"season": 2, "total": 8, "aired": 5}, {"season": 3, "total": 6, "aired": 0}])
        del self.answers["tv/9"]["last_episode_to_air"]

    def test_a_series_opens_when_tmdb_does_not_answer(self):
        self.broken = OSError("no")
        with self.assertLogs("uvicorn.error", "WARNING"):
            self.assertEqual(self.client.get("/api/series/21").json()["episodes"][0]["name"], "One")
        self.asked.clear()
        self.assertEqual(self.make("").get("/api/series/21").status_code, 200)
        self.assertEqual(self.asked, [])

    def watch(self, position, person=""):
        self.client.put(f"/api/movies/11/place{person}", json={"position": position, "length": 6000})

    def test_because_you_watched_follows_the_last_thing_finished(self):
        self.watch(3000)
        self.assertEqual(self.client.get("/api/streaming").json()["loading"], True)     # the service rows aren't made in tests
        self.assertEqual(self.asked, [])
        self.watch(5900)
        row = self.first_row()
        self.assertEqual((row["name"], len(row["titles"])), ("Because you watched Film A", 3))
        self.assertEqual(self.client.get("/api/movies/71").json()["title"], "Like One")
        self.client.put("/api/series/21/episodes/501/watched", json={"watched": True})
        for _ in range(200):
            row = self.first_row()
            if "Show" in row["name"]:
                break
            time.sleep(0.01)
        self.assertEqual(row["name"], "Because you watched Show A")

    def test_because_you_watched_is_personal_and_leaves_out_what_was_finished(self):
        self.watch(5900)
        self.assertIsNotNone(self.first_row())
        other = self.client.post("/api/people", json={"name": "Other", "kids": False}).json()["id"]
        self.assertEqual(self.client.get(f"/api/streaming?person={other}").json()["rows"], [])
        store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        store.save_movie_place(store.people()[0]["id"], "71", 100, 100)
        self.assertFalse([r for r in self.client.get("/api/streaming").json()["rows"] if len(r["titles"]) > 2])

    def test_home_works_when_tmdb_does_not(self):
        self.broken = OSError("no")
        self.watch(5900)
        with self.assertLogs("uvicorn.error", "WARNING"):
            self.assertEqual(self.client.get("/api/streaming").json()["rows"], [])
            time.sleep(0.2)
        count = len(self.asked)
        self.assertEqual(self.client.get("/api/streaming").json()["rows"], [])
        time.sleep(0.05)
        self.assertEqual(len(self.asked), count)        # not at once again

    def test_text_size(self):
        me = self.client.get("/api/people").json()["people"][0]
        self.assertEqual(me["text"], "normal")
        self.assertEqual(self.client.put(f"/api/people/{me['id']}/text", json={"text": "large"}).status_code, 200)
        self.assertEqual(self.client.get("/api/people").json()["people"][0]["text"], "large")
        self.assertEqual(self.client.put(f"/api/people/{me['id']}/text", json={"text": "huge"}).status_code, 422)
        self.assertEqual(self.client.put("/api/people/99/text", json={"text": "large"}).status_code, 404)

    def test_profiles_from_an_older_version(self):
        path = os.path.join(self.tmp.name, "old.db")
        with sqlite3.connect(path) as con:
            con.execute("CREATE TABLE people (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, kids INTEGER NOT NULL DEFAULT 0)")
            con.execute("INSERT INTO people (name) VALUES ('Ann')")
        con.close()
        self.assertEqual([(p["name"], p["text"]) for p in Store(path).people()], [("Ann", "normal")])


if __name__ == "__main__":
    unittest.main()
