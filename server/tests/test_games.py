import os
import sys
import tempfile
import unittest
from datetime import datetime, timezone

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from fastapi.testclient import TestClient

import games
import main
from store import Store

LINEUP = [{"number": n, "name": name} for n, name in (
    ("18", "FOX NEWS HD"), ("150", "FOX BUSINESS HD"), ("9", "FOX 53 (WPGH) PITTSBURGH HD"),
    ("3", "CBS 2 (KDKA) PITTSBURGH HD"), ("6", "WPXI PITTSBURGH (NBC)"), ("48", "ESPN 2 HD"),
    ("49", "ESPN U HD"), ("45", "ESPN HD"), ("39", "NFL NETWORK HD"))]
CHANNELS = [{"id": str(i), "name": name} for i, name in enumerate((
    "NFL on TSN: Panthers vs. Steelers @ Dec 27 13:00 :TSN+  108",
    "NFL   | 4k - 1pm Panthers at Steelers",
    "NFL  | 11 - 1pm Panthers at Steelers",
    "NFL  | 03 - 9/14 1pm Panthers at Steelers",
    "MOVIES: Steelers Panthers history",
    "NFL  | 05 - 12/26 4:30pm Bengals at Colts"))]


def event(number, away, home, date, state, network):
    team = lambda side, t: {"homeAway": side, "team": {"abbreviation": t[0], "name": t[1]}, "score": "7"}
    return {"id": number, "date": date, "status": {"type": {"state": state}}, "competitions": [{
        "competitors": [team("home", home), team("away", away)], "broadcasts": [{"names": [network]}]}]}


PANTHERS = event("1", ("CAR", "Panthers"), ("PIT", "Steelers"), "2026-12-27T18:00Z", "pre", "Fox")
BENGALS = event("2", ("CIN", "Bengals"), ("IND", "Colts"), "2026-12-26T21:30Z", "in", "CBS")
RAMS = event("3", ("LAR", "Rams"), ("SEA", "Seahawks"), "2026-12-25T01:15Z", "post", "Prime Video")
GIANTS = event("4", ("NYG", "Giants"), ("DET", "Lions"), "2026-12-29T01:15Z", "pre", "ESPN")
EVENTS = [GIANTS, BENGALS, RAMS, PANTHERS]


class GamesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = tmp.name
        self.events, self.searches, self.channels = EVENTS, [], CHANNELS

    def schedule(self):
        if self.events is None:
            raise OSError("down")
        return games.parse_schedule({"events": self.events})

    def search(self, base, words):
        self.searches.append(words)
        if self.channels is None:
            raise OSError("down")
        return self.channels

    def games(self, **more):
        now = datetime(2026, 12, 26, 22, 0, tzinfo=timezone.utc)
        return games.Games(Store(os.path.join(self.dir, "t.db")), self.schedule, self.search, now=lambda: now, **more)

    def look(self, teams=(), games=None):
        return (games or self.games()).nfl("http://m.test", LINEUP, teams)

    def test_live_first_then_by_start_and_finished_games_are_left_out(self):
        found = self.look()
        self.assertEqual([g["id"] for g in found["games"]], ["2", "1", "4"])
        self.assertEqual([g["live"] for g in found["games"]], [True, False, False])
        self.assertIsNone(found["problem"])

    def test_chosen_teams_come_first(self):
        found = self.look(["PIT"])["games"]
        self.assertEqual([g["id"] for g in found], ["1", "2", "4"])
        self.assertEqual([g["mine"] for g in found], [True, False, False])

    def test_best_channel_first_and_other_days_left_out(self):
        options = self.look(["PIT"])["games"][0]["options"]
        self.assertEqual([o["path"] for o in options], [
            "/api/tv/channels/2/stream", "/api/tv/channels/1/stream", "/api/tv/channels/0/stream", "/auto/v9"])
        self.assertEqual([o["label"] for o in options], [
            "Game channel", "4K game channel", "NFL on TSN", "FOX 53 (WPGH) PITTSBURGH HD"])
        self.assertEqual([o["other_game"] for o in options], [False, False, False, True])

    def test_networks_match_the_right_channel(self):
        expect = {"Fox": "9", "CBS": "3", "NBC": "6", "ESPN": "45", "ESPN2": "48", "NFL Net": "39"}
        for network, number in expect.items():
            found = games.network_channels({"networks": [network]}, LINEUP)
            self.assertEqual([o["path"] for o in found], [f"/auto/v{number}"], network)
        self.assertEqual(games.network_channels({"networks": ["ABC", "Netflix"]}, LINEUP), [])

    def test_every_antenna_station_on_the_network_is_offered(self):
        station = lambda n, name, network: {"key": f"ant:{n}", "number": n, "name": name, "url": f"http://a/v{n}",
                                            "preset": None, "network": network}
        stations = [station("8.1", "FOX", "Fox"), station("19.1", "WAAA", "CBS"), station("27.2", "WBBB", "Fox")]
        kept = self.games()
        found = kept.nfl("http://m.test", LINEUP, ["PIT"], stations)["games"]
        self.assertEqual([[a["key"] for a in g["antenna"]] for g in found], [["ant:8.1", "ant:27.2"], ["ant:19.1"], []])
        self.assertTrue(found[0]["antenna"][0]["other_game"])
        self.assertEqual(kept.nfl("http://m.test", LINEUP, [], [])["games"][0]["antenna"], [])   # not kept for a minute

    def test_no_scores_are_sent(self):
        self.assertNotIn("score", str(self.look()))

    def test_schedule_down_uses_the_last_one(self):
        self.look()
        self.events = None
        found = self.look()
        self.assertEqual([g["id"] for g in found["games"]], ["2", "1", "4"])
        self.assertIn("schedule", found["problem"])

    def test_manager_down_still_lists_games_and_asks_once(self):
        self.channels = None
        found = self.look()
        self.assertEqual(len(found["games"]), 3)
        self.assertIn("IPTV Manager", found["problem"])
        self.assertEqual(len(self.searches), 1)

    def test_answers_are_kept_for_a_minute(self):
        kept = self.games()
        self.look(games=kept)
        self.look(["PIT"], games=kept)
        self.assertEqual(len(self.searches), 3)

    def test_one_bad_event_does_not_lose_the_rest(self):
        self.events = [{"id": "9"}, {**PANTHERS, "date": "soon"}, BENGALS]
        self.assertEqual([g["id"] for g in self.look()["games"]], ["2"])

    def test_endpoint_uses_the_saved_teams(self):
        http = TestClient(main.create_app(
            self.dir, "http://m.test", fetch=lambda base: LINEUP, antenna=lambda base: [], schedule=self.schedule, search=self.search))
        http.put("/api/settings", json={"changes": {"teams": {"nfl": ["PIT"]}}})
        self.assertEqual(http.get("/api/games/nfl").json()["games"][0]["title"], "Panthers at Steelers")


if __name__ == "__main__":
    unittest.main()
