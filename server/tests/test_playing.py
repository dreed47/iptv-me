import os
import sys
import tempfile
import time
import unittest
import urllib.error
from datetime import datetime, timezone

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from fastapi.testclient import TestClient
from playing import EXPIRE_SECONDS, Playing

TV = "tv-in-the-den"


def face(number, name):
    return {"id": number, "name": name, "character": "Somebody", "profile_path": None}


def listing(minutes, title, episode="", about=""):
    """A show that is on now and started ten minutes ago."""
    def stamp(at):
        return datetime.fromtimestamp(at, timezone.utc).strftime("%Y%m%d%H%M%S +0000")
    start = time.time() - 600
    return (f'<tv><channel id="a"><display-name>One</display-name><lcn>9</lcn></channel><programme channel="a" start="{stamp(start)}" '
            f'stop="{stamp(start + minutes * 60)}"><title>{title}</title><sub-title>{episode}</sub-title><desc>{about}</desc></programme></tv>')


def tv_title(number, name, about=""):
    return {"id": number, "name": name, "overview": about, "first_air_date": "2015-01-01"}


class PlayingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(self.tmp.cleanup)
        self.answers = {
            "search/tv": {"results": [tv_title(9, "Show A")]},
            "search/movie": {"results": [{"id": 8, "title": "Show A", "overview": "", "release_date": "1999-01-01"}]},
            "movie/8/credits": {"cast": [face(1, "Movie Actor")]},
            "tv/9": {"number_of_seasons": 7, "season/2": {"episodes": [{"episode_number": 4, "name": "The Big Day!"}]}},
            "tv/9/aggregate_credits": {"cast": [face(2, "Series Actor")]},
            "tv/9/season/2/episode/4/credits": {"cast": [], "guest_stars": [face(3, "Guest Actor")]},
        }

    def make(self, xml, key="not-a-real-key"):
        client = TestClient(main.create_app(
            self.tmp.name, "http://manager.test", movie_pause=0,
            fetch=lambda base: [{"number": "9", "name": "One"}],
            manager_guide=lambda base: xml,
            movies=lambda base: {"movies": [{"id": "11", "title": "Show A", "year": "1999", "is_4k": False, "added": ""}]},
            series_list=lambda base: {"series": []}, movie=lambda base, number: {"id": number, "seconds": 6000, "plot": ""},
            tmdb_key=key, tmdb=self.tmdb))
        for _ in range(100):                    # the listings load on their own
            if client.get("/api/guide").json()["channels"]:
                break
            time.sleep(0.02)
        return client

    def tmdb(self, key, path, query):
        if path not in self.answers:
            raise urllib.error.HTTPError("http://tmdb.test", 404, "No", {}, None)
        return self.answers[path]

    def names(self, client, path="/api/cast/live?channel=9"):
        reply = client.get(path)
        self.assertEqual(reply.status_code, 200, reply.text)
        return [p["name"] for g in reply.json()["groups"] for p in g["people"]]

    def test_an_episode_is_found_by_its_name_and_brings_guest_stars(self):
        self.assertEqual(self.names(self.make(listing(30, "Show A", "the big day"))), ["Series Actor", "Guest Actor"])

    def test_an_unknown_episode_still_shows_the_regulars(self):
        self.assertEqual(self.names(self.make(listing(120, "Show A", "Other"))), ["Series Actor"])

    def test_the_length_tells_a_movie_from_a_series(self):
        self.assertEqual(self.names(self.make(listing(30, "Show A"))), ["Series Actor"])

    def test_a_long_show_without_an_episode_is_a_movie(self):
        self.assertEqual(self.names(self.make(listing(120, "Show A (1999)"))), ["Movie Actor"])

    def test_the_story_can_tell_that_a_long_show_is_a_series(self):
        self.answers["search/tv"]["results"][0]["overview"] = "Singers compete before famous coaches"
        self.assertEqual(self.names(self.make(listing(120, "Show A", "", "More singers compete tonight."))), ["Series Actor"])

    def test_the_story_picks_between_series_of_the_same_name(self):
        self.answers["search/tv"]["results"].insert(0, tv_title(5, "Show A", "A garage in London"))
        self.answers["search/tv"]["results"][1]["overview"] = "Haunted mansion residents"
        self.assertEqual(self.names(self.make(listing(30, "Show A", "", "Residents of the mansion argue."))), ["Series Actor"])

    def test_a_show_nobody_knows_has_no_cast(self):
        self.assertEqual(self.names(self.make(listing(30, "Local News"))), [])

    def test_kids_only_ask_about_their_own_channels(self):
        client = self.make(listing(30, "Show A"))
        kid = client.post("/api/people", json={"name": "Kid", "kids": True}).json()["id"]
        self.assertEqual(client.get(f"/api/cast/live?channel=9&person={kid}").status_code, 404)
        self.assertEqual(client.get(f"/api/lookup?q=show&person={kid}").status_code, 403)
        self.assertEqual(client.get("/api/cast/live?channel=10").status_code, 404)

    def test_the_phone_sees_what_a_tv_plays_until_it_stops(self):
        client = self.make(listing(30, "Show A", "The Big Day"))
        self.assertEqual(client.get("/api/playing").json()["playing"], [])
        live = {"tv": "Den", "kind": "live", "id": "9", "title": "One"}
        self.assertEqual(client.put(f"/api/playing/{TV}", json=live).status_code, 200)
        row = client.get("/api/playing").json()["playing"][0]
        self.assertEqual((row["tv"], row["title"], row["detail"]), ("Den", "Show A", "The Big Day · One"))
        self.assertEqual(self.names(client, f"/api/playing/{TV}/cast"), ["Series Actor", "Guest Actor"])
        film = {"tv": "Den", "kind": "movie", "id": "11", "title": "Show A"}
        client.put(f"/api/playing/{TV}", json=film)
        self.assertEqual(self.names(client, f"/api/playing/{TV}/cast"), ["Movie Actor"])
        client.put(f"/api/playing/{TV}", json={"tv": "Den", "kind": "game", "title": "A at B"})
        self.assertEqual(self.names(client, f"/api/playing/{TV}/cast"), [])
        client.delete(f"/api/playing/{TV}")
        self.assertEqual(client.get("/api/playing").json()["playing"], [])
        self.assertEqual(client.get(f"/api/playing/{TV}/cast").status_code, 404)

    def test_a_tv_gets_a_name_of_your_own(self):
        client = self.make(listing(60, "Show A"))
        film = {"tv": "Model 55X", "kind": "movie", "id": "11", "title": "Show A"}
        name = lambda text: client.put(f"/api/playing/{TV}/name", json={"name": text}).status_code
        shown = lambda: client.get("/api/playing").json()["playing"][0]["tv"]
        self.assertEqual(name("Den"), 404)                      # it plays nothing
        client.put(f"/api/playing/{TV}", json=film)
        self.assertEqual((name("  Big   den "), shown()), (200, "Big den"))
        client.delete(f"/api/playing/{TV}")
        client.put(f"/api/playing/{TV}", json=film)
        self.assertEqual(shown(), "Big den")
        self.assertEqual((name("x" * 41), shown()), (422, "Big den"))
        self.assertEqual((name(" "), shown()), (200, "Model 55X"))

    def test_a_tv_that_goes_quiet_disappears(self):
        now = [0]
        playing = Playing(lambda: now[0])
        playing.says("a", {"title": "A"})
        now[0] = EXPIRE_SECONDS - 1
        playing.says("b", {"title": "B"})
        self.assertEqual(list(playing.now()), ["a", "b"])
        now[0] = EXPIRE_SECONDS + 1
        self.assertEqual(list(playing.now()), ["b"])

    def test_any_title_or_actor_can_be_looked_up(self):
        client = self.make(listing(30, "Show A"))
        self.answers["search/multi"] = {"results": [
            {"media_type": "movie", "id": 8, "title": "Show A", "release_date": "1999-01-01"},
            {"media_type": "movie", "id": 66, "title": "Not for here", "adult": True},
            {"media_type": "person", "id": 2, "name": "Series Actor", "known_for": [{"name": "Show A"}]}]}
        found = client.get("/api/lookup?q=show").json()
        self.assertEqual([(t["title"], t["year"], t["tmdb"]) for t in found["titles"]], [("Show A", "1999", 8)])
        self.assertEqual([(p["name"], p["character"]) for p in found["people"]], [("Series Actor", "Show A")])
        self.assertEqual(self.names(client, "/api/lookup/movie/8"), ["Movie Actor"])
        self.assertEqual(client.get("/api/lookup/movie/eight").status_code, 404)

    def test_without_a_key_there_is_no_cast(self):
        client = self.make(listing(30, "Show A"), key="")
        self.assertFalse(client.get("/api/config").json()["live_cast"])
        self.assertEqual(client.get("/api/cast/live?channel=9").status_code, 404)


if __name__ == "__main__":
    unittest.main()
