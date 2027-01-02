import asyncio
import os
import sys
import tempfile
import threading
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from fastapi.testclient import TestClient
from remote import GAP_SECONDS, HOLD_SECONDS, STALE_SECONDS, TAPS, TVS, Full, Remote

TV, OTHER = "tv-in-the-den", "tv-in-the-attic"
OWN = {"X-IPTV-Me": "1"}


async def stays():
    return False


async def leaves():
    return True


class LineTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.now = 1000.0
        self.remote = Remote(lambda: self.now)

    async def ask(self, tv=TV, left=stays):
        question = asyncio.create_task(self.remote.listen(tv, "Den", left))
        await asyncio.sleep(0.01)
        return question

    async def test_a_tap_ends_the_wait_at_once(self):
        question = await self.ask()
        self.assertEqual(self.remote.tvs(), {TV: "Den"})
        began = time.monotonic()
        self.assertTrue(self.remote.tap(TV, "ok"))
        self.assertEqual(await question, ["ok"])
        self.assertLess(time.monotonic() - began, 0.5)

    async def test_taps_between_two_questions_wait_in_order(self):
        question = await self.ask()
        self.remote.tap(TV, "up")
        await question
        self.remote.tap(TV, "down")
        self.remote.tap(TV, "ok")
        self.assertEqual(await self.remote.listen(TV, "Den", stays), ["down", "ok"])

    async def test_an_old_tap_is_never_pressed(self):
        question = await self.ask()
        self.remote.tap(TV, "up")
        await question
        self.remote.tap(TV, "ok")
        self.now += STALE_SECONDS
        question = await self.ask()
        self.assertFalse(question.done())
        self.remote.tap(TV, "down")
        self.assertEqual(await question, ["down"])

    async def test_a_tv_that_stops_asking_is_gone(self):
        question = await self.ask()
        self.remote.tap(TV, "up")
        await question
        self.now += GAP_SECONDS
        self.assertEqual(self.remote.tvs(), {})
        self.assertFalse(self.remote.tap(TV, "ok"))

    async def test_a_tv_that_hangs_up_is_gone_at_once(self):
        self.assertEqual(await self.remote.listen(TV, "Den", leaves), [])
        self.assertEqual(self.remote.tvs(), {})

    async def test_a_cut_question_is_gone_at_once(self):
        question = await self.ask()
        question.cancel()
        await asyncio.gather(question, return_exceptions=True)
        self.assertEqual(self.remote.tvs(), {})

    async def test_the_wait_ends_without_taps(self):
        question = await self.ask()
        self.now += HOLD_SECONDS
        self.assertEqual(await question, [])
        self.assertEqual(self.remote.tvs(), {TV: "Den"})

    async def test_a_newer_question_takes_over(self):
        old = await self.ask()
        new = await self.ask()
        self.assertEqual(await old, [])
        self.remote.tap(TV, "ok")
        self.assertEqual(await new, ["ok"])

    async def test_each_tv_gets_its_own_taps(self):
        den, attic = await self.ask(), await self.ask(OTHER)
        self.remote.tap(OTHER, "ok")
        self.assertEqual(await attic, ["ok"])
        self.assertFalse(den.done())
        den.cancel()

    async def test_limits(self):
        question = await self.ask()
        for i in range(TAPS + 5):
            self.remote.tap(TV, i)
        self.assertEqual(await question, list(range(5, TAPS + 5)))
        more = [await self.ask(f"number-{i:04}") for i in range(TVS - 1)]
        with self.assertRaises(Full):
            await self.remote.listen(OTHER, "Attic", stays)
        for q in more:
            q.cancel()


class RemoteTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(self.tmp.cleanup)
        self.http = TestClient(main.create_app(self.tmp.name, "", fetch=lambda base: []))

    def listening(self, taps):
        """A TV that waits, until it got something."""
        def ask():
            taps.extend(self.http.get(f"/api/remote/{TV}", params={"name": "Den"}, headers=OWN).json()["taps"])
        thread = threading.Thread(target=ask)
        thread.start()
        for _ in range(200):
            if self.http.get("/api/remote").json()["tvs"]:
                return thread
            time.sleep(0.01)
        self.fail("the TV never showed up")

    def test_from_the_page_to_the_tv(self):
        self.assertEqual(self.http.get("/api/remote").json(), {"on": True, "tvs": []})
        for body in ({"key": "ok"}, {"search": "  show \n a "}):
            taps = []
            thread = self.listening(taps)
            self.assertEqual(self.http.get("/api/remote").json()["tvs"], [{"id": TV, "name": "Den", "kind": None, "pauses": False}])
            self.assertEqual(self.http.post(f"/api/remote/{TV}", json=body, headers=OWN).status_code, 200)
            thread.join(5)
            self.assertEqual(taps, [{"search": "show a"} if "search" in body else body])

    def test_the_page_knows_what_can_pause(self):
        person = self.http.get("/api/people").json()
        person = (person["people"] if isinstance(person, dict) else person)[0]["id"]
        thread = self.listening([])
        for kind in ("live", "movie"):
            said = self.http.put(f"/api/playing/{TV}", params={"person": person}, json={"tv": "Den", "kind": kind, "id": "1", "title": "Show", "detail": ""})
            self.assertEqual(said.status_code, 200)
            tv = self.http.get("/api/remote").json()["tvs"][0]
            self.assertEqual((tv["kind"], tv["pauses"]), (kind, kind == "movie"))      # this TV app is an older one
        for kind in ("live", "game"):
            self.http.put(f"/api/playing/{TV}", params={"person": person}, json={"tv": "Den", "kind": kind, "title": "Show", "pauses": True})
            self.assertTrue(self.http.get("/api/remote").json()["tvs"][0]["pauses"])
        self.http.delete(f"/api/playing/{TV}")
        self.assertIsNone(self.http.get("/api/remote").json()["tvs"][0]["kind"])
        self.http.post(f"/api/remote/{TV}", json={"key": "ok"}, headers=OWN)
        thread.join(5)

    def test_only_the_own_page_and_app(self):
        self.assertEqual(self.http.post(f"/api/remote/{TV}", json={"key": "ok"}).status_code, 403)
        self.assertEqual(self.http.get(f"/api/remote/{TV}", params={"name": "Den"}).status_code, 403)

    def test_a_tv_that_is_not_there(self):
        self.assertEqual(self.http.post(f"/api/remote/{TV}", json={"key": "ok"}, headers=OWN).status_code, 404)

    def test_only_known_buttons(self):
        for body in ({}, {"key": "power"}, {"search": " "}, {"search": "x" * 101}, {"key": "ok", "search": "x"}):
            self.assertEqual(self.http.post(f"/api/remote/{TV}", json=body, headers=OWN).status_code, 422, body)

    def test_turned_off(self):
        self.http.put("/api/settings", json={"changes": {"remote": False}})
        self.assertEqual(self.http.get("/api/remote").json(), {"on": False, "tvs": []})
        self.assertEqual(self.http.get(f"/api/remote/{TV}", params={"name": "Den"}, headers=OWN).status_code, 404)
        self.assertEqual(self.http.post(f"/api/remote/{TV}", json={"key": "ok"}, headers=OWN).status_code, 404)

    def test_the_page_has_every_button(self):
        page = self.http.get("/").text
        for key in ("up", "down", "left", "right", "ok", "back", "play", "louder", "quieter"):
            self.assertIn(f'data-key="{key}"', page)
        self.assertIn('id="openRemote"', page)


if __name__ == "__main__":
    unittest.main()
