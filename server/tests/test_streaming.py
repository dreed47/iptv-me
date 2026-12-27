import os
import sys
import tempfile
import time
import unittest
import urllib.error
from datetime import date
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from fastapi.testclient import TestClient
from store import Store
from streaming import PROVIDERS, Streaming, discover, one_row, title_of

KEY = "not-a-real-key"


class StreamingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)     # details may still be saving
        self.addCleanup(self.tmp.cleanup)
        self.asked, self.batches, self.languages, self.changed, self.broken = [], [], [], [], None
        self.picked = {"movies": [], "series": []}
        self.streaming = Streaming(Store(os.path.join(self.tmp.name, "iptv-me.db")), KEY, self.tmdb, self.find)

    def tmdb(self, key, path, query):
        self.assertEqual(key, KEY)
        if self.broken:
            raise self.broken
        self.asked.append((path, query))
        if path.startswith("genre/"):
            return {"genres": [{"id": 1, "name": "Drama"}]}
        if query["with_watch_providers"] != "15" or query["page"] > 1:
            return {"results": []}
        new = "vote_count.gte" in query
        if path == "discover/movie":
            names = ["Film A", "Film B", "Not At Provider"]
            return {"results": [
                {"title": n, "release_date": f"2026-0{3 - i if new else 1}-01", "overview": "Plot", "genre_ids": [1, 99],
                 "vote_average": 7.25, "poster_path": "/p.jpg", "backdrop_path": None} for i, n in enumerate(names)
            ]}
        return {"results": [{"name": "Show A", "first_air_date": "2026-02-15", "origin_country": ["US"]}]}

    def find(self, base, titles, language):
        self.batches.append(titles)
        self.languages.append(language)
        numbers = {"Film A": "11", "Film B": "12", "Show A": "11"}
        return [
            {"id": numbers[t["title"]], "is_4k": False, "id_4k": "911" if t["title"] == "Film A" else None, "picked": False}
            if t["title"] in numbers else None for t in titles
        ]

    def client(self):
        app = main.create_app(
            self.tmp.name, "http://manager.test", movie_pause=0,
            movies=lambda base: {"movies": self.picked["movies"]}, series_list=lambda base: {"series": self.picked["series"]},
            movie=lambda base, number: {"id": number, "seconds": 6000, "plot": "Longer plot"},
            series=lambda base, number: {"id": number, "episodes": [
                {"id": "501", "season": 1, "number": 1, "name": "One", "seconds": 3000}]},
            pick=self.pick,
        )
        return TestClient(app)

    def pick(self, base, kind, number, on):
        if self.broken:
            raise self.broken
        self.changed.append((base, kind, number, on))
        if not on:
            self.picked[kind] = []
            return
        self.picked[kind] = [{"id": number, "title": "Film A", "year": "2026", "is_4k": False, "added": "2026-12-27T00:00:00Z"}]

    def rows(self):
        return {r["name"]: [(t["kind"], t["title"]) for t in r["titles"]] for r in self.streaming.saved()["rows"]}

    def test_rows_mix_movies_and_series_and_leave_out_what_is_missing(self):
        self.streaming.refresh("http://manager.test")
        self.assertEqual(self.rows(), {
            "Popular on Hulu": [("movie", "Film A"), ("series", "Show A"), ("movie", "Film B")],
            "New on Hulu": [("movie", "Film A"), ("series", "Show A"), ("movie", "Film B")],
        })
        film = self.streaming.title("movie", "11")
        self.assertEqual((film["genres"], film["rating"], film["backdrop"], film["id_4k"]), (["Drama"], "7.2", "", "911"))
        self.assertEqual(film["poster"], "https://image.tmdb.org/t/p/w342/p.jpg")
        self.assertEqual(self.streaming.title("series", "11")["title"], "Show A")
        self.assertEqual(len(self.batches), 1)
        self.assertEqual(self.batches[0][0], {"kind": "movie", "title": "Film A", "year": 2026, "service": "hulu", "countries": []})

    def test_a_hidden_service_has_no_rows_but_comes_back_at_once(self):
        self.streaming.refresh("http://manager.test")
        app = main.create_app(
            self.tmp.name, "http://manager.test", tmdb_key=KEY, tmdb=self.tmdb, find=self.find,
            movies=lambda base: {"movies": []}, series_list=lambda base: {"series": []},
        )
        shown = lambda: TestClient(app).get("/api/streaming").json()["rows"]
        every = [row["name"] for row in shown()]
        self.assertIn("New on Hulu", every)
        self.streaming.store.save_settings({"hidden_services": ["hulu"]})
        self.assertEqual([row["name"] for row in shown()], [name for name in every if "Hulu" not in name])
        self.streaming.store.save_settings({"hidden_services": []})
        self.assertEqual([row["name"] for row in shown()], every)

    def test_a_long_list_goes_to_the_manager_in_parts_and_stays_in_order(self):
        self.streaming.refresh("http://manager.test")
        whole = self.rows()
        self.batches.clear()
        with mock.patch("streaming.FIND_TITLES", 2):
            self.streaming.refresh("http://manager.test", time.time())
        self.assertGreater(len(self.batches), 1)
        self.assertLessEqual(max(map(len, self.batches)), 2)
        self.assertEqual(self.rows(), whole)

    def test_a_new_service_makes_the_rows_again_at_once(self):
        self.streaming.refresh("http://manager.test")
        saved = self.streaming.saved()
        saved["services"].pop("pbs")
        self.streaming.store.cache_put("streaming", saved)
        self.streaming.refresh("http://manager.test")
        self.assertEqual(len(self.batches), 2)
        self.streaming.refresh("http://manager.test")
        self.assertEqual(len(self.batches), 2)

    def test_asks_once_a_day_and_after_a_refresh(self):
        self.streaming.refresh("http://manager.test")
        self.streaming.refresh("http://manager.test")
        self.assertEqual(len(self.batches), 1)
        self.streaming.refresh("http://manager.test", time.time())
        self.assertEqual(len(self.batches), 2)

    def test_a_failure_keeps_the_old_rows_waits_and_never_logs_the_key(self):
        self.streaming.refresh("http://manager.test")
        before = self.rows()
        self.broken = urllib.error.HTTPError(f"https://x.test/?api_key={KEY}", 401, KEY, {}, None)
        with self.assertLogs("uvicorn.error") as log:
            self.streaming.refresh("http://manager.test", time.time())
        self.assertNotIn(KEY, " ".join(log.output))
        self.assertEqual(self.rows(), before)
        self.broken = None
        self.streaming.refresh("http://manager.test", time.time())
        self.assertEqual(len(self.batches), 1)

    def test_a_new_language_makes_the_rows_again_at_once(self):
        store, base = self.streaming.store, "http://manager.test"
        store.cache_put("streaming", {"at": time.time(), "services": PROVIDERS, "rows": []})      # no language: English
        self.streaming.refresh(base)
        self.assertEqual(self.languages, [])
        self.broken = OSError("down")
        self.streaming.refresh(base, time.time())                           # a failure starts the wait
        self.broken = None
        store.save_settings({"language": "es"})
        self.streaming.refresh(base)
        self.streaming.refresh(base)
        self.assertEqual((self.languages, self.streaming.saved()["language"]), (["es"], "es"))
        self.assertTrue(self.asked and all(query["language"] == "es" for _, query in self.asked))
        self.assertFalse([query for _, query in self.asked if "with_original_language" in query])
        self.broken = OSError("down")
        store.save_settings({"language": "fr"})
        self.streaming.refresh(base)
        self.broken = None
        self.streaming.refresh(base)                                        # one try, then the wait
        self.assertEqual((self.languages, self.streaming.saved()["language"]), (["es"], "es"))

    def test_saving_a_language_wakes_the_background_check(self):
        app = main.create_app(
            self.tmp.name, "http://manager.test", watch=600, tmdb_key=KEY, tmdb=self.tmdb, find=self.find,
            movies=lambda base: {"movies": []}, series_list=lambda base: {"series": []},
        )
        http = TestClient(app)

        def wait_for(languages):
            end = time.time() + 10
            while self.streaming.saved()["language"] != languages[-1] or self.languages != languages:
                self.assertLess(time.time(), end, self.languages)
                time.sleep(0.02)

        wait_for(["en"])
        http.put("/api/settings", json={"changes": {"language": "de"}})
        wait_for(["en", "de"])

    def test_nothing_is_asked_without_a_key(self):
        quiet = Streaming(self.streaming.store, "", self.tmdb, self.find)
        quiet.refresh("http://manager.test")
        self.assertEqual(self.asked, [])
        reply = self.client().get("/api/streaming").json()
        self.assertEqual(reply, {"rows": [], "credit": "", "loading": False})

    def test_questions_and_untidy_answers(self):
        path, query = discover("series", "350", True, 1, date(2026, 12, 27))
        self.assertEqual((path, str(query["first_air_date.lte"])), ("discover/tv", "2026-12-27"))
        self.assertNotIn("without_genres", discover("movie", "350", False, 1, date(2026, 12, 27))[1])
        self.assertEqual(discover("movie", "350", False, 1, date(2026, 12, 27))[1]["with_original_language"], "en")
        blank = title_of("movie", {"title": "X", "poster_path": "/../a?b", "release_date": None, "vote_average": 0}, {})
        self.assertEqual((blank["year"], blank["poster"], blank["rating"]), ("", "", ""))
        a, b = {"kind": "movie", "id": "1", "n": 1}, {"kind": "movie", "id": "2"}
        self.assertEqual(one_row([a, b, {**a, "n": 2}]), [a, b])

    def test_started_titles_stay_after_the_rows_change(self):
        self.streaming.refresh("http://manager.test")
        http = self.client()
        self.assertEqual(http.get("/api/movies").json()["movies"], [])
        http.put("/api/movies/11/place", json={"position": 600, "length": 6000})
        self.assertEqual(http.get("/api/series/11").json()["title"], "Show A")
        http.put("/api/series/11/episodes/501/place", json={"position": 700, "length": 3000})
        self.streaming.store.cache_put("streaming", {"at": time.time(), "rows": []})
        for kind, title in (("movies", "Film A"), ("series", "Show A")):
            rows = http.get(f"/api/{kind}").json()[kind]
            self.assertEqual([(r["title"], r["picked"], r["watched"] > 0) for r in rows], [(title, False, True)])
        self.assertEqual(http.get("/api/series/11").json()["next"]["position"], 700)
        self.assertEqual(http.get("/api/series/12").status_code, 404)

    def test_rows_know_the_place_and_adding_picks_the_title(self):
        self.streaming.refresh("http://manager.test")
        http = self.client()

        def film():
            return http.get("/api/streaming").json()["rows"][0]["titles"][0]

        self.assertEqual((film()["picked"], film()["position"], film()["plot"]), (False, 0, "Plot"))
        http.put("/api/movies/11/place", json={"position": 600, "length": 6000})
        self.assertEqual((film()["picked"], film()["position"], film()["id_4k"]), (False, 600, "911"))
        self.assertEqual(http.put("/api/movies/11/picked").status_code, 200)
        self.assertEqual(self.changed, [("http://manager.test", "movies", "11", True)])
        self.assertEqual((film()["picked"], film()["position"]), (True, 600))
        self.assertEqual([(m["id"], m["picked"]) for m in http.get("/api/movies").json()["movies"]], [("11", True)])
        self.assertEqual(http.delete("/api/movies/11/picked").status_code, 200)      # started, so it stays as an extra
        self.assertEqual(self.changed[-1], ("http://manager.test", "movies", "11", False))
        self.assertEqual([(m["id"], m["picked"]) for m in http.get("/api/movies").json()["movies"]], [("11", False)])

    def test_a_watchlist_title_stays_and_never_reaches_iptv_manager(self):
        self.streaming.refresh("http://manager.test")
        http = self.client()
        for kind in ("movies", "series"):
            def mine():
                return [(r["id"], r["picked"], r["listed"] > 0) for r in http.get(f"/api/{kind}").json()[kind]]

            self.assertEqual(http.put(f"/api/{kind}/11/watchlist").status_code, 200)
            self.assertEqual(http.put(f"/api/{kind}/99/watchlist").status_code, 404)
            self.assertEqual(http.put(f"/api/{kind}/1x/watchlist").status_code, 404)
            self.assertEqual(mine(), [("11", False, True)])
            shown = [t for t in http.get("/api/streaming").json()["rows"][0]["titles"] if t["id"] == "11" and t["kind"] == ("movie" if kind == "movies" else "series")]
            self.assertTrue(shown[0]["listed"])
        self.streaming.store.cache_put("streaming", {"at": time.time(), "rows": []})
        self.assertEqual(mine(), [("11", False, True)])
        other = http.post("/api/people", json={"name": "Other", "kids": False}).json()
        other = next(p["id"] for p in http.get("/api/people").json()["people"] if p["name"] == "Other")
        self.assertFalse(any(r["listed"] for r in http.get(f"/api/series?person={other}").json()["series"]))
        self.assertEqual(http.delete("/api/series/11/watchlist").status_code, 200)
        self.assertFalse(any(listed for _, _, listed in mine()))
        self.assertEqual(self.changed, [])

    def test_a_watchlist_title_outlives_the_shared_library(self):
        self.streaming.refresh("http://manager.test")
        http = self.client()
        http.put("/api/movies/11/picked")
        http.put("/api/movies/11/watchlist")
        self.assertEqual([m["id"] for m in http.get("/api/movies").json()["movies"]], ["11"])
        self.streaming.store.cache_put("streaming", {"at": time.time(), "rows": []})
        http.delete("/api/movies/11/picked")
        self.assertEqual([(m["title"], m["picked"], m["listed"] > 0) for m in http.get("/api/movies").json()["movies"]], [("Film A", False, True)])

    def test_adding_reports_what_went_wrong(self):
        http = self.client()
        self.assertEqual(http.put("/api/movies/1x/picked").status_code, 404)
        self.broken = urllib.error.HTTPError("http://manager.test", 404, "", {}, None)
        self.assertEqual(http.put("/api/series/12/picked").status_code, 404)
        self.broken = OSError("down")
        self.assertEqual(http.put("/api/movies/12/picked").status_code, 502)


if __name__ == "__main__":
    unittest.main()
