import os
import sys
import tempfile
import unittest
import urllib.error
from datetime import date

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from cast import age_of, pick_match, roles_of, sections
from fastapi.testclient import TestClient

KEY = "not-a-real-key"


def face(number, name, character, **more):
    return {"id": number, "name": name, "character": character, "profile_path": f"/{number}.jpg", **more}


def credit(number, title, character, votes, **more):
    return {"id": number, "media_type": "movie", "title": title, "character": character, "vote_count": votes, "order": 0,
            "release_date": "2010-05-01", "genre_ids": [], **more}


class CastTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)     # details may still be saving
        self.addCleanup(self.tmp.cleanup)
        self.asked, self.wanted, self.broken, self.find_broken = [], [], None, None
        self.answers = {
            "search/movie": {"results": [
                {"id": 7, "title": "Film A", "release_date": "1980-01-01"}, {"id": 8, "title": "Film A", "release_date": "2020-01-01"}]},
            "movie/8/credits": {"cast": [face(1, "Ann Actor", "Boss"), face(2, "Bo Player", "Clerk")]},
            "search/tv": {"results": [{"id": 9, "name": "Show A", "first_air_date": "2015-01-01"}]},
            "tv/9/aggregate_credits": {"cast": [
                {"id": 1, "name": "Ann Actor", "profile_path": None, "roles": [{"character": "Mia"}, {"character": "Mia's twin"}]},
                {"id": 3, "name": "Cy Regular", "profile_path": None, "roles": [{"character": "Lou"}]}]},
            "tv/9/season/2/episode/4/credits": {"cast": [face(3, "Cy Regular", "Lou")], "guest_stars": [face(4, "Di Guest", "Nurse")]},
            "person/1": {"id": 1, "name": "Ann Actor", "profile_path": "/a.jpg", "birthday": "1970-06-15", "deathday": None,
                         "combined_credits": {"cast": [
                             credit(50, "Small Film", "Extra", 10), credit(51, "Big Film", "Hero", 9000),
                             credit(52, "Chat", "Self", 90000), credit(8, "Film A", "Boss", 500, release_date="2020-01-01")]}},
        }
        self.client = self.make(KEY)

    def make(self, key):
        return TestClient(main.create_app(
            self.tmp.name, "http://manager.test", movie_pause=0,
            movies=lambda base: {"movies": [{"id": "11", "title": "Film A", "year": "2020", "is_4k": False, "added": ""}]},
            series_list=lambda base: {"series": [{"id": "21", "title": "Show A", "year": "2015", "is_4k": False, "added": ""}]},
            movie=lambda base, number: {"id": number, "seconds": 6000, "plot": "Plot"},
            series=lambda base, number: {"id": number, "episodes": [
                {"id": "501", "season": 2, "number": 4, "name": "One", "seconds": 3000}]},
            tmdb_key=key, tmdb=self.tmdb, find=self.find))

    def tmdb(self, key, path, query):
        self.assertEqual(key, KEY)
        self.asked.append(path)
        if self.broken:
            raise self.broken
        if path not in self.answers:
            raise urllib.error.HTTPError("http://tmdb.test", 404, "No", {}, None)
        return self.answers[path]

    def find(self, base, titles, language):
        self.wanted.append([t["title"] for t in titles])
        if self.find_broken:
            raise self.find_broken
        numbers = {"Film A": "11", "Big Film": "77"}
        return [{"id": numbers[t["title"]], "is_4k": False, "id_4k": None} if t["title"] in numbers else None for t in titles]

    def groups(self, path):
        reply = self.client.get(path)
        self.assertEqual(reply.status_code, 200, reply.text)
        return {g["name"]: g.get("people") or g["titles"] for g in reply.json()["groups"]}

    def test_a_movie_shows_who_plays_whom(self):
        cast = self.groups("/api/cast/movie/11")
        self.assertEqual([(p["name"], p["character"]) for p in cast["Cast"]], [("Ann Actor", "Boss"), ("Bo Player", "Clerk")])
        self.assertEqual(cast["Cast"][0]["photo"], "https://image.tmdb.org/t/p/w185/1.jpg")

    def test_an_episode_brings_its_guest_stars(self):
        cast = self.groups("/api/cast/series/21?season=2&episode=4")
        self.assertEqual([p["name"] for p in cast["Guest stars in this episode"]], ["Di Guest"])
        self.assertEqual([p["name"] for p in cast["Cast"]], ["Cy Regular", "Ann Actor"])
        self.assertEqual(cast["Cast"][1]["character"], "Mia / Mia's twin")

    def test_an_episode_tmdb_does_not_know_still_shows_the_regulars(self):
        self.assertEqual(list(self.groups("/api/cast/series/21?season=9&episode=9")), ["Cast"])

    def test_answers_are_remembered_but_failures_are_not(self):
        self.broken = OSError("secret address")
        with self.assertLogs("uvicorn.error", "WARNING") as logs:
            self.assertEqual(self.client.get("/api/cast/movie/11").status_code, 502)
        self.assertNotIn("secret", str(logs.output))
        self.broken = None
        self.groups("/api/cast/movie/11")
        count = len(self.asked)
        self.groups("/api/cast/movie/11")
        self.assertEqual(len(self.asked), count)

    def test_a_person_has_roles_best_known_first_and_marks_what_the_provider_has(self):
        reply = self.client.get("/api/actors/1").json()
        self.assertEqual((reply["name"], reply["born"], reply["died"]), ("Ann Actor", "1970", ""))
        best = reply["groups"][0]["titles"]
        self.assertEqual([(t["title"], t["id"], t["character"]) for t in best],
                         [("Big Film", "77", "Hero"), ("Film A", "11", "Boss"), ("Small Film", "", "Extra")])
        self.assertTrue(best[1]["picked"])
        self.assertFalse(best[0]["picked"])

    def test_a_role_can_be_opened_and_put_on_the_watchlist(self):
        self.assertEqual(self.client.get("/api/movies/77").status_code, 404)
        self.client.get("/api/actors/1")
        self.assertEqual(self.client.get("/api/movies/77").json()["title"], "Big Film")
        self.assertEqual(self.client.put("/api/movies/77/watchlist").status_code, 200)

    def test_roles_show_when_iptv_manager_is_away(self):
        self.find_broken = OSError()
        with self.assertLogs("uvicorn.error", "WARNING"):
            roles = self.groups("/api/actors/1")["Best known for"]
        self.assertEqual({t["id"] for t in roles}, {""})
        self.find_broken = None
        self.assertEqual(self.groups("/api/actors/1")["Best known for"][0]["id"], "77")

    def test_kids_see_only_their_own_titles(self):
        kid = self.client.post("/api/people", json={"name": "Kid", "kids": True}).json()["id"]
        self.assertEqual(self.client.get(f"/api/cast/movie/11?person={kid}").status_code, 404)
        self.client.put("/api/kids/movie/11", json={"allowed": True, "name": "Film A"})
        self.assertIn("Cast", self.groups(f"/api/cast/movie/11?person={kid}"))
        self.assertEqual([t["title"] for t in self.groups(f"/api/actors/1?person={kid}")["Best known for"]], ["Film A"])

    def test_without_a_key_there_is_no_cast(self):
        self.assertTrue(self.client.get("/api/config").json()["cast"])
        plain = self.make("")
        self.assertFalse(plain.get("/api/config").json()["cast"])
        self.assertEqual(plain.get("/api/cast/movie/11").status_code, 404)
        self.assertEqual(self.asked, [])

    def test_unknown_titles_and_people(self):
        self.answers["search/movie"] = {"results": [{"id": 5, "title": "Another", "release_date": "2020-01-01"}]}
        self.assertEqual(self.groups("/api/cast/movie/11"), {})
        for path in ("/api/cast/movie/99", "/api/cast/live/1", "/api/actors/999", "/api/actors/1..", "/api/cast/movie/abc"):
            self.assertIn(self.client.get(path).status_code, (404, 422), path)

    def test_the_right_title_is_matched(self):
        old = {"id": 1, "title": "Heat", "release_date": "1986-01-01", "poster_path": "/old.jpg"}
        new = {"id": 2, "title": "Heat", "release_date": "1995-01-01", "poster_path": "/new.jpg"}
        self.assertEqual(pick_match([old, new], "heat!", "1996"), new)
        self.assertEqual(pick_match([old, new], "Heat", ""), old)
        self.assertEqual(pick_match([old, new], "Heat", "", "http://pictures.test/w600/new.jpg"), new)
        self.assertIsNone(pick_match([old, new], "Heat", "2024"))
        self.assertIsNone(pick_match([old, new], "Heat Wave", "1995"))

    def test_roles_once_each(self):
        roles = roles_of([
            credit(1, "Twins", "Ann", 5), credit(1, "Twins", "Bea", 5), credit(2, "Secret", "X", 99, adult=True),
            credit(3, "News", "Anchor", 99, media_type="tv", name="News", genre_ids=[10763]),
            credit(4, "Night Show", "Self - Guest", 99)])
        self.assertEqual([(r["title"], r["character"]) for r in roles], [("Twins", "Ann / Bea")])

    def test_ages(self):
        today = date(2026, 6, 14)
        self.assertEqual(age_of("1970-06-15", None, today), 55)
        self.assertEqual(age_of("1970-06-15", "2000-06-15", today), 30)
        self.assertIsNone(age_of(None, None, today))
        self.assertIsNone(age_of("1970", None, today))

    def test_groups_without_guests_are_one(self):
        people = [{"id": str(n)} for n in range(9)]
        self.assertEqual([len(g["people"]) for g in sections(people, [])], [9])
        self.assertEqual([len(g["people"]) for g in sections(people, [{"id": "0"}])], [7, 1, 1])


if __name__ == "__main__":
    unittest.main()
