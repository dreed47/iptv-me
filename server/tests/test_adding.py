import os
import sys
import tempfile
import threading
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import adding
import main
from fastapi.testclient import TestClient
from store import Store

HOUSE = [{"GuideNumber": "5", "GuideName": "US: NEWS ONE HD", "ImageURL": "http://pictures.test/5.png"},
         {"GuideNumber": "6", "GuideName": "US: FILMS"}]


def channel(number, tag, title):
    return {"id": number, "name": f"{tag}: {title} RAW", "title": title, "tag": tag}


class AddingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(self.tmp.cleanup)
        self.house, self.asked, self.broken, self.listed = list(HOUSE), [], None, []
        self.offered = [channel("100", "US", "News One"), channel("101", "UK", "News One"), channel("102", "US", "Garden")]
        self.start()
        self.client.post("/api/people", json={"name": "Other", "kids": False})
        self.client.post("/api/people", json={"name": "Small", "kids": True})
        self.people = {p["name"]: str(p["id"]) for p in self.client.get("/api/people").json()["people"]}

    def start(self):
        self.client = TestClient(main.create_app(
            self.tmp.name, "http://manager.test", fetch=lambda base: main.parse_lineup(self.house),
            manager_guide=lambda base: "<tv/>", find_channels=self.find, added_guide=self.listings, movie_pause=0))

    def find(self, base, text, language):
        if self.broken:
            raise self.broken
        self.asked.append((base, text, language))
        return self.offered

    def listings(self, base, wanted):
        """"Garden" always has a show on. Nothing is known about the others."""
        self.listed.append([c["id"] for c in wanted])
        now = int(time.time())
        show = {"start": now - 600, "end": now + 600, "title": "Roses", "episode": "", "about": ""}
        return [[show, {**show, "start": now + 90000, "end": now + 90600}] if "Garden" in c["name"] else [] for c in wanted]

    def guide(self, who="Me"):
        for thread in threading.enumerate():
            if getattr(getattr(thread, "_target", None), "__name__", "") == "load":
                thread.join(5)
        return self.client.get("/api/guide", params=self.by(who)).json()["channels"]

    def search(self, text="news", who="Me"):
        return self.client.get("/api/channels/find", params={"q": text, **self.by(who)})

    def by(self, who):
        return {"person": self.people[who]} if who != "Me" else {}

    def favorite(self, key, on=True, who="Me"):
        return self.client.put(f"/api/channels/{key}", json={"favorite": on}, params=self.by(who)).status_code

    def config(self, who="Me"):
        return self.client.get("/api/config", params=self.by(who)).json()

    def test_search_leaves_out_what_the_house_list_has(self):
        found = self.search("  news   one ").json()["channels"]
        self.assertEqual(self.asked, [("http://manager.test", "news one", "en")])
        self.assertEqual([(c["key"], c["name"], c["tag"], c["favorite"]) for c in found],
                         [("feed:101", "News One", "UK", False), ("feed:102", "Garden", "US", False)])
        self.assertEqual(found[0]["path"], "/api/tv/channels/101/stream")
        self.assertEqual(self.search("n").json(), {"channels": []})
        self.assertEqual(len(self.asked), 1)

    def test_a_hidden_house_channel_can_be_found(self):
        self.client.put("/api/channels/5", json={"shown": False})
        self.assertEqual(self.search().json()["channels"][0]["key"], "feed:100")

    def test_an_added_channel_is_only_for_who_added_it(self):
        self.search()
        self.assertEqual(self.favorite("feed:102"), 200)
        self.start()                                                # and it is saved
        mine = self.config()
        self.assertEqual([c["name"] for c in mine["channels"]], ["NEWS ONE HD", "FILMS", "Garden"])
        self.assertEqual(mine["channels"][2], {
            "key": "feed:102", "path": "/api/tv/channels/102/stream", "tag": "US", "number": "", "name": "Garden",
            "preset": None, "favorite": True, "image": None, "grade": None})
        self.assertEqual(mine["favorites"], ["feed:102"])
        for who in ("Other", "Small"):
            self.assertNotIn("Garden", [c["name"] for c in self.config(who)["channels"]])
        self.assertEqual([c["name"] for c in self.client.get("/api/favorites").json()["channels"]], ["Garden"])
        self.assertTrue(self.search().json()["channels"][1]["favorite"])

    def test_a_channel_shows_the_house_picture_or_else_the_providers_own(self):
        for c, logo in zip(self.offered, ("http://pictures.test/100.png", "http://pictures.test/101.png", "http://pictures.test/102.png")):
            c["logo"] = logo
        self.offered += [{**channel("103", "US", "Odd"), "logo": "javascript:alert(1)"}, {**channel("104", "US", "Plain"), "logo": ""}]
        found = {c["key"]: c["image"] for c in self.search().json()["channels"]}
        self.assertEqual(found, {"feed:101": "http://pictures.test/5.png", "feed:102": "http://pictures.test/102.png",
                                 "feed:103": None, "feed:104": None})
        self.favorite("feed:102")
        self.start()                                                # and it is saved
        self.assertEqual(self.config()["channels"][2]["image"], "http://pictures.test/102.png")

    def test_removing_the_favorite_removes_the_channel(self):
        self.search()
        self.favorite("feed:102")
        self.favorite("feed:102", who="Other")
        self.favorite("feed:102", False)
        self.assertEqual(len(self.config()["channels"]), 2)
        self.assertEqual(len(self.config("Other")["channels"]), 3)
        self.client.delete(f"/api/people/{self.people['Other']}")
        self.assertEqual(Store(os.path.join(self.tmp.name, "iptv-me.db")).added_channels(), {})

    def test_added_channels_get_listings_soon_after(self):
        self.search()
        self.assertEqual(self.guide(), {})
        self.assertEqual(self.listed, [])
        self.favorite("feed:102")
        self.assertEqual([s["title"] for s in self.guide()["feed:102"]], ["Roses"])      # a day ahead, no further
        self.favorite("feed:101")                                   # one more, right after that
        self.assertEqual(self.guide()["feed:101"], [])              # known to have none
        self.assertEqual(self.listed, [["102"], ["102", "101"]])
        self.assertEqual((self.guide("Other"), self.guide("Small")), ({}, {}))
        self.start()                                                # and they are saved
        self.assertEqual(sorted(self.client.get("/api/guide").json()["channels"]), ["feed:101", "feed:102"])
        self.assertEqual(len(self.listed), 2)

    def test_the_house_copy_stands_in_for_an_added_channel(self):
        self.search()
        self.favorite("6")
        self.favorite("feed:102")
        self.house.append({"GuideNumber": "9", "GuideName": "US: GARDEN HD"})
        self.start()
        config = self.config()
        self.assertEqual([c["name"] for c in config["channels"]], ["NEWS ONE HD", "FILMS", "GARDEN HD"])
        self.assertEqual(config["favorites"], ["6", "9"])
        self.client.put("/api/favorites", json={"channels": ["9", "6"]})
        self.assertEqual(self.config()["favorites"], ["9", "6"])
        self.house.pop()
        self.start()
        self.assertEqual(self.config()["favorites"], ["feed:102", "6"])       # the person keeps their own
        self.house.append({"GuideNumber": "9", "GuideName": "US: GARDEN HD"})
        self.start()
        self.favorite("9", False)
        self.assertEqual(self.config()["favorites"], ["6"])

    def test_an_empty_house_list_is_fine(self):
        self.house.clear()
        self.start()
        self.assertEqual(self.config()["channels"], [])
        self.assertEqual(len(self.search().json()["channels"]), 3)
        self.favorite("feed:100")
        self.assertEqual([c["name"] for c in self.config()["channels"]], ["News One"])

    def test_kids_can_not_search_or_add(self):
        self.search()
        self.assertEqual(self.search(who="Small").status_code, 403)
        self.assertEqual(self.favorite("feed:102", who="Small"), 403)

    def test_an_unknown_channel_is_refused_and_a_silent_manager_reported(self):
        self.assertEqual(self.favorite("feed:999"), 404)
        self.broken = OSError()
        self.assertEqual(self.search().status_code, 502)

    def test_a_found_channel_can_be_the_one_playing(self):
        self.search()
        self.assertEqual(self.client.get("/api/cast/live", params={"channel": "feed:102"}).json()["groups"], [])
        self.assertEqual(self.client.get("/api/cast/live", params={"channel": "feed:999"}).status_code, 404)


class RefreshTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        self.adding = adding.Adding(self.store, main.same_name, current=lambda base, wanted: self.current(wanted))
        for number, title in (("1", "One"), ("2", "Two"), ("3", "Three")):
            self.store.add_channel(1, f"feed:{number}", {"provider_name": f"US: {title}", "title": title, "tag": "US"})

    def names(self):
        saved = self.store.added_channels()
        return [(key, saved[key]["title"]) for key in self.store.favorites(1)]

    def test_follows_channels_that_traded_numbers_and_keeps_one_that_is_gone(self):
        self.store.save_channel("feed:1", {"preset": "SMOOTH"})
        asked = []

        def current(wanted):
            asked.extend(wanted)
            return [{"id": "2"}, {"id": "1"}, None]

        self.current = current
        self.adding.refresh("http://manager.test")
        self.assertEqual(asked[0], {"id": "1", "name": "US: One"})
        self.assertEqual(self.names(), [("feed:2", "One"), ("feed:1", "Two"), ("feed:3", "Three")])
        self.assertEqual(self.store.channel_choices()["feed:2"]["preset"], "SMOOTH")

    def test_pictures_follow_and_a_missing_one_keeps_the_old(self):
        self.current = lambda wanted: [{"id": "2", "logo": "http://pictures.test/one.png"}, {"id": "1", "logo": ""}, None]
        self.adding.refresh("http://manager.test")
        self.current = lambda wanted: [{"id": c["id"], "logo": ""} for c in wanted]
        self.adding.refresh("http://manager.test")
        self.assertEqual({c["title"]: c["image"] for c in self.store.added_channels().values()},
                         {"One": "http://pictures.test/one.png", "Two": None, "Three": None})

    def test_channels_added_before_there_were_pictures(self):
        with self.store._db() as con:
            con.execute("ALTER TABLE added_channels DROP COLUMN image")
        store = Store(os.path.join(self.tmp.name, "iptv-me.db"))
        self.assertEqual([c["image"] for c in store.added_channels().values()], [None, None, None])

    def test_two_that_became_one_stay_one(self):
        self.current = lambda wanted: [{"id": "9"}, {"id": "9"}, {"id": "3"}]
        self.adding.refresh("http://manager.test")
        self.assertEqual([key for key, _ in self.names()], ["feed:9", "feed:3"])

    def test_a_silent_manager_changes_nothing(self):
        def current(wanted):
            raise OSError

        self.current = current
        with self.assertRaises(OSError):
            self.adding.refresh("http://manager.test")
        self.assertEqual(len(self.names()), 3)


if __name__ == "__main__":
    unittest.main()
