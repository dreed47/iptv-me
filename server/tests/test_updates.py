"""The check for a newer release. It never reaches the internet here."""
import json
import os
import re
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import main
import updates
from fastapi.testclient import TestClient


class UpdatesTest(unittest.TestCase):
    def setUp(self):
        self.now, self.asked = 0, 0
        self.answer = {"tag_name": "v0.19", "body": "- One\r\n- Two\r\n"}

    def fetch(self):
        self.asked += 1
        if isinstance(self.answer, Exception):
            raise self.answer
        return self.answer

    def make(self, version="0.18", **more):
        return updates.Updates(self.fetch, version=version, clock=lambda: self.now, **more)

    def test_numbers_are_compared_as_numbers(self):
        self.assertGreater(updates.numbers("v0.18"), updates.numbers("0.9"))
        self.assertGreater(updates.numbers("0.18.1"), updates.numbers("0.18"))
        self.assertEqual(updates.numbers("1.0"), updates.numbers("1"))
        for bad in ("", None, "beta 1", "0.18-rc1", "0.18\n0.19", "v", "1.2.3.4.5", 18, "٣.٤"):
            self.assertIsNone(updates.numbers(bad), bad)

    def test_a_newer_release_is_offered_with_its_notes(self):
        self.assertEqual(self.make().state(), {"version": "0.18", "latest": "0.19", "available": True, "notes": "- One\n- Two"})

    def test_the_same_release_shows_whats_new_and_an_older_one_nothing(self):
        same, ahead = self.make("0.19").state(), self.make("0.20").state()
        self.assertEqual((same["available"], same["notes"]), (False, "- One\n- Two"))
        self.assertEqual((ahead["available"], ahead["notes"]), (False, ""))

    def test_asks_only_every_few_hours_and_sooner_after_a_failure(self):
        check = self.make()
        check.state(), check.state()
        self.assertEqual(self.asked, 1)
        self.now += updates.FRESH_SECONDS
        self.answer = OSError("no internet")
        self.assertTrue(check.state()["available"])      # keeps what it knew
        check.state()
        self.assertEqual(self.asked, 2)
        self.now += updates.RETRY_SECONDS
        check.state()
        self.assertEqual(self.asked, 3)

    def test_odd_answers_offer_nothing(self):
        for odd in (OSError(), {}, [], {"tag_name": None}, {"tag_name": "beta 1"}):
            self.answer = odd
            self.assertEqual(self.make().state(), {"version": "0.18", "latest": None, "available": False, "notes": ""})
        self.answer = {"tag_name": "0.19", "body": None}
        self.assertEqual(self.make().state()["notes"], "")

    def test_a_beta_home_gets_the_newest_of_any_kind_and_others_ask_for_the_official_one(self):
        rows = [{"tag_name": "v0.9"}, {"tag_name": "v0.21", "draft": True}, {"tag_name": "nightly"},
                {"tag_name": "v0.20", "prerelease": True, "body": "- New"}, {"tag_name": "v0.19"}]
        for app, beta, answer, latest in ((app, *case) for app in (updates.ME, updates.MANAGER)
                                          for case in ((True, rows, "0.20"), (False, rows[-1], "0.19"))):
            feed = f"https://api.github.com/repos/dreed47/{app}/releases" + ("?per_page=10" if beta else "/latest")
            reply = mock.MagicMock()
            reply.__enter__.return_value.read.return_value = json.dumps(answer).encode()
            with mock.patch.object(updates.urllib.request, "urlopen", return_value=reply) as opened:
                self.assertEqual(updates.Updates(version="0.18", beta=beta, app=app).state()["latest"], latest)
            self.assertEqual(opened.call_args.args[0].full_url, feed)
        self.assertTrue(updates.FEED.endswith("/releases/latest"))

    def test_the_switch_asks_again_at_once(self):
        copy = self.make()
        self.assertEqual(copy.state()["latest"], "0.19")
        self.answer = {"tag_name": "0.20", "body": ""}
        copy.follow(False)
        self.assertEqual(copy.state()["latest"], "0.19")
        copy.follow(True)
        self.assertEqual((copy.beta, copy.state()["latest"]), (True, "0.20"))

    def test_a_press_asks_now_but_not_again_and_again(self):
        check = self.make()
        check.state()
        self.now += updates.PRESS_SECONDS - 1
        self.assertTrue(check.check())                   # the answer from a moment ago
        self.assertEqual(self.asked, 1)
        self.now += 1
        self.answer = {"tag_name": "0.20", "body": ""}
        self.assertTrue(check.check())
        self.assertEqual((self.asked, check.state()["latest"]), (2, "0.20"))
        self.now += updates.PRESS_SECONDS
        self.answer = OSError("no internet")
        self.assertFalse(check.check())
        self.assertEqual(check.state()["latest"], "0.20")      # keeps what it knew
        self.assertFalse(check.check())
        self.assertEqual(self.asked, 3)
        self.now += updates.PRESS_RETRY_SECONDS
        self.answer = {"tag_name": "0.21", "body": ""}
        self.assertTrue(check.check())

    def test_the_check_button_says_if_github_answered(self):
        mine = {"X-IPTV-Me": "1"}
        with tempfile.TemporaryDirectory() as folder:
            http = TestClient(main.create_app(folder, "", updates=self.make()))
            self.assertEqual(http.post("/api/update/check").status_code, 403)
            self.assertEqual(self.asked, 0)
            said = http.post("/api/update/check", headers=mine).json()
            self.assertEqual((said["answered"], said["available"], said["latest"], said["button"]), (True, True, "0.19", False))
            self.assertIsNone(said["manager"])           # no IPTV Manager address yet
            self.now += updates.PRESS_SECONDS
            self.answer = OSError("no internet")
            said = http.post("/api/update/check", headers=mine).json()
            self.assertEqual((said["answered"], said["latest"]), (False, "0.19"))
        with tempfile.TemporaryDirectory() as folder:
            http = TestClient(main.create_app(folder, "", updates=self.make(on=False)))
            self.assertEqual(http.post("/api/update/check", headers=mine).status_code, 409)

    def test_off_never_asks(self):
        self.assertFalse(self.make(on=False).state()["available"])
        self.assertEqual(self.asked, 0)

    def test_the_request_names_nobody_and_large_answers_are_refused(self):
        reply = mock.MagicMock()
        reply.__enter__.return_value.read.return_value = b"x" * (updates.MAX_BYTES + 1)
        with mock.patch.object(updates.urllib.request, "urlopen", return_value=reply) as opened:
            self.assertRaises(ValueError, updates.fetch_release)
        request = opened.call_args.args[0]
        self.assertTrue(request.full_url.startswith("https://api.github.com/"))
        self.assertEqual(request.headers, {"User-agent": "update-check", "Accept": "application/vnd.github+json"})

    def test_the_app_tells_its_version(self):
        with tempfile.TemporaryDirectory() as folder:
            http = TestClient(main.create_app(folder, "", updates=self.make()))
            self.assertTrue(http.get("/api/update").json()["available"])
            self.assertEqual(http.get("/health").json(), {"ok": True, "version": "0.18"})
            with mock.patch.dict(os.environ, {"UPDATE_COMMAND": "sh ~/iptv/update.sh"}):
                self.assertEqual(http.get("/api/update").json()["command"], "sh ~/iptv/update.sh")

    def test_version_changelog_and_app_go_together(self):
        root = os.path.dirname(updates.HERE)
        version = updates.installed()
        self.assertIsNotNone(updates.numbers(version))
        with open(os.path.join(root, "CHANGELOG.md"), encoding="utf-8") as f:
            self.assertEqual(re.search(r"^## (\S+)", f.read(), re.M)[1], version)


if __name__ == "__main__":
    unittest.main()
