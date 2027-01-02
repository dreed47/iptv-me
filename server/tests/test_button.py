"""Update now on the main page. The computer's helper is a file that the test writes itself."""
import os
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
import updates
from button import ANSWER_SECONDS, LONGEST_SECONDS, Button
from fastapi.testclient import TestClient
from store import Store

MINE = {"X-IPTV-Me": "1"}
PAGE = "/api/update/button"


class ButtonTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(tmp.cleanup)
        self.folder = os.path.join(tmp.name, "button")
        os.makedirs(os.path.join(self.folder, "ask"))
        os.makedirs(os.path.join(self.folder, "said"))
        self.flag = os.path.join(self.folder, "ask", "now")
        self.late = 0
        self.latest = "0.19"
        self.manager = {"/api/update?beta=off": {"available": True, "latest": "0.5"}, "/api/active_streams": {"streams": []}}
        self.asked = []
        os.mkdir(os.path.join(tmp.name, "data"))
        self.http = TestClient(main.create_app(
            os.path.join(tmp.name, "data"), "http://manager.test", fetch=lambda base: [], ask=self.ask,
            updates=updates.Updates(lambda: {"tag_name": self.latest, "body": ""}, version="0.18"),
            manager_updates=updates.Updates(lambda: {"tag_name": "0.5"}, app=updates.MANAGER),
            button=Button(self.folder, clock=lambda: time.time() + self.late)))

    def ask(self, address, path):
        self.asked.append(path)
        return self.manager.get(path, {})

    def test_beta_versions_cover_both_apps(self):
        self.assertFalse(self.http.get("/api/config").json()["beta"])
        self.http.put("/api/settings", json={"changes": {"beta": True}}, headers=MINE)
        self.assertTrue(self.http.get("/api/config").json()["beta"])
        self.assertTrue(self.http.get("/api/update").json()["beta"])
        self.says("ready\n")
        self.page()
        self.assertIn("/api/update?beta=on", self.asked)
        self.assertEqual(self.http.put("/api/settings", json={"changes": {"beta": "yes"}}, headers=MINE).status_code, 422)

    def test_passes_on_a_refused_subscription(self):
        self.assertEqual(self.http.get("/api/problems").json(), {"problems": []})      # an older IPTV Manager
        self.manager["/api/accounts/problems"] = {"problems": [
            {"id": 2, "name": "Second", "message": "The subscription ended.", "covered": True, "url": "http://provider.test/secret"}, "odd"]}
        self.assertEqual(self.http.get("/api/problems").json(), {"problems": [
            {"name": "Second", "message": "The subscription ended.", "covered": True}]})
        self.manager["/api/accounts/problems"] = {"problems": "odd"}
        self.assertEqual(self.http.get("/api/problems").json(), {"problems": []})

    def says(self, text):
        with open(os.path.join(self.folder, "said", "state"), "w", encoding="utf-8") as f:
            f.write(text)

    def page(self):
        return self.http.get(PAGE).json()

    def press(self, anyway=False):
        return self.http.post(PAGE, json={"anyway": anyway}, headers=MINE)

    def test_without_the_helper_there_is_no_button(self):
        self.assertEqual(self.page(), {"button": False})
        self.assertFalse(self.http.get("/api/update").json()["button"])
        self.assertEqual(self.press().status_code, 404)
        self.assertFalse(os.path.exists(self.flag))
        self.assertEqual(self.asked, [])

    def test_names_every_app_with_a_new_version(self):
        self.says("ready\n")
        self.assertEqual(self.page()["newer"], ["IPTV Me 0.19", "IPTV Manager 0.5"])
        self.manager = {}
        self.assertEqual(self.page()["newer"], ["IPTV Me 0.19"])
        self.manager = {"/api/update?beta=off": {"available": True, "latest": "<b>odd", "version": "0.4"}}
        self.assertEqual(self.page()["newer"], ["IPTV Me 0.19"])
        self.assertTrue(self.http.get("/api/update").json()["button"])

    def test_check_for_updates_finds_a_manager_version_that_the_manager_doesnt_know_yet(self):
        self.says("ready\n")
        self.latest = "0.18"
        self.manager["/api/update?beta=off"] = {"version": "0.4", "latest": "0.4", "available": False, "command": "sh up.sh"}
        self.assertEqual(self.page()["newer"], [])
        self.assertEqual(self.press().status_code, 409)
        said = self.http.post("/api/update/check", headers=MINE).json()
        self.assertEqual(said["manager"], {"answered": True, "version": "0.4", "latest": "0.5", "available": True, "command": "sh up.sh"})
        self.assertFalse(said["available"])
        self.assertEqual(self.page()["newer"], ["IPTV Manager 0.5"])
        self.assertEqual(self.press().json(), {"doing": "working"})         # no wait

    def test_check_for_updates_when_the_manager_is_new_or_silent(self):
        self.manager["/api/update?beta=off"] = {"version": "0.5", "latest": "0.4", "available": False}
        said = self.http.post("/api/update/check", headers=MINE).json()["manager"]
        self.assertEqual((said["available"], said["latest"]), (False, "0.5"))
        self.manager = {}
        said = self.http.post("/api/update/check", headers=MINE).json()["manager"]
        self.assertEqual((said["version"], said["available"]), (None, False))

    def test_the_list_of_versions_has_both_servers_and_each_tv(self):
        say = lambda tv, version, **more: self.http.put("/api/versions/tv", json={"tv": tv, "version": version}, **more).status_code
        self.latest = "0.60"
        self.manager["/api/update?beta=off"] = {"version": "0.4", "latest": "0.4", "available": False, "command": "sh up.sh"}
        said = self.http.get("/api/versions").json()
        self.assertEqual(said["server"], {"version": "0.18", "latest": "0.60", "available": True})
        self.assertEqual((said["manager"]["version"], said["manager"]["available"], said["tvs"]), ("0.4", False, []))
        self.assertEqual(say("Den", "0.18"), 403)                       # not for a page of another website
        for odd in ("", "new", "<b>1", "0.1.2.3.4.5"):
            self.assertEqual(say("Den", odd, headers=MINE), 422)
        self.assertEqual([say("Den", "0.59", headers=MINE), say("Attic", "0.60", headers=MINE), say("Den", "0.60", headers=MINE)], [200] * 3)
        say("Bedroom", "0.59", headers=MINE)
        # An app from before 0.59 says what it plays, but not its version.
        self.http.put("/api/playing/tv-in-the-cellar", json={"tv": "Cellar", "kind": "movie", "title": "A movie"})
        tvs = self.http.get("/api/versions").json()["tvs"]
        self.assertEqual([(t["name"], t["version"], t["available"]) for t in tvs],
                         [("Attic", "0.60", False), ("Bedroom", "0.59", True), ("Cellar", None, True), ("Den", "0.60", False)])

    def test_a_tv_that_is_gone_drops_out_of_the_versions(self):
        store = Store(os.path.join(self.folder, "versions.db"))
        with patch("store.time.time", return_value=1000.0):
            store.save_tv_version("Old", "0.59")
        with patch("store.time.time", return_value=1000.0 + 61 * 86400):
            store.save_tv_version("New", "0.59")
            self.assertEqual(store.tv_versions(), {"New": "0.59"})

    def test_a_press_leaves_an_empty_file(self):
        self.says("ready\n")
        self.assertEqual(self.press().json(), {"doing": "working"})
        self.assertEqual(os.path.getsize(self.flag), 0)
        self.assertEqual(self.page()["doing"], "working")
        self.assertEqual(self.press().json(), {"doing": "working"})

    def test_another_website_cant_press_it(self):
        self.says("ready\n")
        self.assertEqual(self.http.post(PAGE, json={"anyway": True}).status_code, 403)
        self.assertFalse(os.path.exists(self.flag))

    def test_nothing_new_nothing_to_do(self):
        self.says("ready\n")
        self.latest, self.manager = "0.18", {}
        self.assertEqual(self.press().status_code, 409)
        self.assertFalse(os.path.exists(self.flag))

    def test_asks_first_when_somebody_watches(self):
        self.says("ready\n")
        self.manager["/api/active_streams"] = {"streams": [{"session_id": "a"}]}
        self.assertEqual(self.press().json(), {"doing": "watching"})
        self.assertFalse(os.path.exists(self.flag))
        self.assertEqual(self.press(anyway=True).json(), {"doing": "working"})
        self.assertTrue(os.path.exists(self.flag))

    def test_a_helper_that_never_answers(self):
        self.says("ready\n")
        self.press()
        self.late = ANSWER_SECONDS + 5
        self.assertEqual(self.page()["doing"], "failed")
        self.assertFalse(os.path.exists(self.flag))         # so it doesn't start hours later
        self.assertIn("didn’t start", self.page()["message"])
        self.late = 0
        self.press()
        self.assertEqual(self.page()["doing"], "working")

    def test_passes_on_what_the_helper_says(self):
        self.says("working\n")
        self.assertEqual((self.page()["doing"], self.page()["newer"]), ("working", []))
        self.assertEqual(self.asked, [])                    # IPTV Manager restarts then
        self.says("failed\nYou have the old one again.\n")
        self.assertEqual((self.page()["doing"], self.page()["message"]), ("failed", "You have the old one again."))
        self.says("done\n")
        self.assertEqual((self.page()["doing"], self.page()["message"]), ("done", ""))
        self.says("<b>odd" * 1000)
        self.assertEqual((self.page()["doing"], self.page()["message"]), ("ready", ""))

    def test_an_update_that_never_ends(self):
        self.says("working\n")
        self.late = LONGEST_SECONDS + 5
        self.assertEqual(self.page()["doing"], "failed")
        self.assertEqual(self.press().json(), {"doing": "working"})


if __name__ == "__main__":
    unittest.main()
