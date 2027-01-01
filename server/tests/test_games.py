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

    def schedule(self, sport, now):
        if self.events is None:
            raise OSError("down")
        return games.parse_schedule({"events": self.events}, sport)

    def search(self, base, words):
        self.searches.append(words)
        if self.channels is None:
            raise OSError("down")
        return self.channels

    def games(self, **more):
        now = datetime(2026, 12, 26, 22, 0, tzinfo=timezone.utc)
        return games.Games(Store(os.path.join(self.dir, "t.db")), self.schedule, self.search, now=lambda: now, **more)

    def look(self, teams=(), games=None):
        return (games or self.games()).list("nfl", "http://m.test", LINEUP, teams)

    def test_live_first_then_by_start_and_finished_games_are_left_out(self):
        found = self.look()
        self.assertEqual([g["id"] for g in found["games"]], ["2", "1", "4"])
        self.assertEqual([g["live"] for g in found["games"]], [True, False, False])
        self.assertIsNone(found["problem"])

    def test_chosen_teams_come_first(self):
        found = self.look(["PIT"])["games"]
        self.assertEqual([g["id"] for g in found], ["1", "2", "4"])
        self.assertEqual([g["mine"] for g in found], [True, False, False])

    def test_chosen_teams_with_no_game_today(self):
        # It is December 26 for the test: Bengals play now, Steelers tomorrow, and the Bills not at all.
        self.assertEqual(self.look(["PIT", "CIN", "BUF"])["idle"], ["Buffalo Bills", "Pittsburgh Steelers"])
        self.assertEqual(self.look()["idle"], [])

    def test_a_game_that_is_over_was_still_today(self):
        self.events = [event("5", ("BUF", "Bills"), ("MIA", "Dolphins"), "2026-12-26T18:00Z", "post", "CBS")]
        self.assertEqual(self.look(["BUF", "MIA", "PIT"])["idle"], ["Pittsburgh Steelers"])

    def test_no_game_today_needs_a_fresh_schedule(self):
        self.look(["BUF"])
        self.events = None
        self.assertEqual(self.look(["BUF"])["idle"], [])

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
        found = kept.list("nfl", "http://m.test", LINEUP, ["PIT"], stations)["games"]
        self.assertEqual([[a["key"] for a in g["antenna"]] for g in found], [["ant:8.1", "ant:27.2"], ["ant:19.1"], []])
        self.assertTrue(found[0]["antenna"][0]["other_game"])
        self.assertEqual(kept.list("nfl", "http://m.test", LINEUP, [], [])["games"][0]["antenna"], [])   # not kept for a minute

    def with_listings(self, antenna=None, manager=None, kept=None):
        """The Panthers at Steelers game, on two Fox stations and channel 9, with these listings by channel."""
        station = lambda n, name: {"key": f"ant:{n}", "number": n, "name": name, "url": f"http://a/v{n}", "preset": None, "network": "Fox"}
        start = int(datetime(2026, 12, 27, 18, 0, tzinfo=timezone.utc).timestamp())
        def shows(titles):
            return {number: [{"start": start - 3600, "end": start, "title": "Panthers at Steelers preview", "episode": "", "about": ""},
                             {"start": start, "end": start + 10800, "title": title, "episode": "", "about": about}]
                    for number, (title, about) in (titles or {}).items()}
        return (kept or self.games()).list("nfl", "http://m.test", LINEUP, ["PIT"], [station("8.1", "FOX"), station("27.2", "WBBB")],
                                           {"antenna": shows(antenna), "manager": shows(manager)})["games"][0]

    def antenna(self, game):
        return [(a["number"], a["other_game"]) for a in game["antenna"]]

    def test_a_station_listed_with_the_game_is_the_only_one_offered(self):
        this = ("NFL Football", "Carolina Panthers at Pittsburgh Steelers")
        for other in (("Car Repair Secrets!", "Save on repairs."), ("NFL Football", "Bengals at Colts"), ("NFL Football", "")):
            self.assertEqual(self.antenna(self.with_listings({"8.1": other, "27.2": this})), [("27.2", False)], other)

    def test_a_station_listed_with_something_else_is_left_out(self):
        self.assertEqual(self.antenna(self.with_listings({"8.1": ("Car Repair Secrets!", "")})), [("27.2", True)])
        self.assertEqual(self.antenna(self.with_listings({"8.1": ("Rams at Seahawks", "")})), [("27.2", True)])   # even one that is over

    def test_a_station_that_does_not_say_which_game_keeps_the_warning(self):
        both = [("8.1", True), ("27.2", True)]
        self.assertEqual(self.antenna(self.with_listings()), both)
        self.assertEqual(self.antenna(self.with_listings({"8.1": ("NFL Football", ""), "27.2": ("Steelers Football", "")})), both)

    def test_a_provider_channel_listed_with_the_game_goes_first(self):
        first = self.with_listings(manager={"9": ("Panthers at Steelers", "")})["options"][0]
        self.assertEqual((first["path"], first["other_game"]), ("/auto/v9", False))
        paths = [o["path"] for o in self.with_listings(manager={"9": ("Bengals at Colts", "")})["options"]]
        self.assertEqual((len(paths), "/auto/v9" in paths), (3, False))

    def test_a_provider_channel_with_the_wrong_listings_keeps_the_warning(self):
        last = self.with_listings(manager={"9": ("Chicago Fire", "")})["options"][-1]
        self.assertEqual((last["path"], last["other_game"]), ("/auto/v9", True))

    def test_a_game_that_runs_past_its_listing_keeps_its_station(self):
        kept = self.games()
        self.with_listings({"27.2": ("Panthers at Steelers", "")}, kept=kept)
        self.assertEqual(self.antenna(self.with_listings(kept=kept)), [("27.2", False)])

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


def option(sport, away, home, name, start="2026-12-27T23:00Z", now=datetime(2026, 12, 27, 17, 0, tzinfo=timezone.utc)):
    """The label this channel gets for this game, or None when it is not offered."""
    game = {"names": [away, home], "start": start}
    found = games.game_channels(game, [{"id": "1", "name": name}], sport, now)
    return found[0]["label"] if found else None


class OtherSportsTest(unittest.TestCase):
    def nba(self, name, **more):
        return option("nba", ["Raptors"], ["Celtics"], name, **more)

    def nhl(self, name, **more):
        return option("nhl", ["Jets"], ["Panthers"], name, **more)

    def college(self, name, **more):
        return option("ncaaf", ["Oklahoma St", "Oklahoma State"], ["Texas"], name, **more)

    def test_labels(self):
        self.assertEqual(self.nba("NBA  | 02 - 5pm Raptors at Celtics"), "Game channel")
        self.assertEqual(self.nba("NBA  | 4K - 5pm Raptors at Celtics"), "4K game channel")
        self.assertEqual(self.nba("Raptors vs Celtics | Sun 27 Dec 17:00 EST | US: NBA PASS PPV 11"), "NBA PASS PPV 11")
        self.assertEqual(self.nba("Raptors vs Celtics | Sun 27 Dec 17:00 EST | US: SOCCER PPV 61"), "SOCCER PPV 61")
        self.assertEqual(self.nhl("US (ESPN+ 100) | Jets vs. Panthers (Panthers Broadcast) (2026-12-27 18:00:05)"), "ESPN+, Panthers Broadcast")

    def test_the_same_team_names_in_another_sport_do_not_match(self):
        self.assertIsNone(self.nhl("NFL  | 02 - 1pm Jets at Panthers"))
        self.assertIsNone(self.nba("NCAAB: Raptors at Celtics"))
        self.assertIsNone(self.college("US (ESPN+ 7) | Men's Basketball: Oklahoma State vs. Texas (2026-12-27 18:00:05)"))
        self.assertIsNone(self.college("Oklahoma State vs Texas | US: PPV 3"))

    def test_a_college_can_go_by_either_name(self):
        for name in ("NCAAF | 01 - Oklahoma St at Texas", "NCAAF | 01 - Oklahoma State at Texas"):
            self.assertEqual(self.college(name), "Game channel")
        self.assertEqual(games.search_words({"names": [["Oklahoma St", "Oklahoma State"], ["Texas"]]}, "ncaaf"), "Oklahoma Texas")
        self.assertEqual(games.search_words({"names": [["Jets"], ["Panthers"]]}, "nfl"), "NFL Jets Panthers")

    def test_other_languages_and_ended_games_are_left_out(self):
        self.assertIsNone(self.nba("Raptors vs Celtics | SE: VIAPLAY 4"))
        self.assertIsNone(self.nba("NBA | Raptors vs Celtics (ESP)"))
        for ending in ("TeliaPlay SE  16", "Tv2Play DK  03", "Disney+ SE  06", "Viaplay NL  05", "Ruutu  09", "VG  02"):
            self.assertIsNone(self.nba(f"NBA: Raptors @ Celtics @ Dec 27 18:00 :{ending}"), ending)
        self.assertIsNone(self.nba("NBA: French Language Broadcast Raptors vs Celtics @ Dec 27 6:00 PM :Sportsnet+  11"))
        self.assertIsNotNone(self.nba("NBA: Raptors @ Celtics @ Dec 27 18:00 :TSN+  33"))
        self.assertIsNone(self.nba("ENDED | Raptors vs Celtics | US: NBA PASS PPV 11"))

    def test_days(self):
        self.assertIsNone(self.nba("NBA | Raptors at Celtics 26 Dec 17:00"))
        self.assertIsNone(self.nba("NBA | Raptors at Celtics", start="2026-12-29T00:00Z"))      # no day means today
        for name, day in {
            "x (2026-12-27 17:00:05)": (12, 27), "x 27 Dec 14:30": (12, 27), "x Dec 27 13:00": (12, 27), "x 9/14 1pm": (9, 14),
            "x 28-12-2026 | 02:30 (GMT)": (12, 27), "x 27-12-2026": (12, 27), "x 99-99-2026 | 02:30": None, "x 4K 02": None,
        }.items():
            self.assertEqual(games.named_day(name), day, name)

    def test_only_six(self):
        many = [{"id": str(i), "name": f"NBA | {i} - Raptors at Celtics"} for i in range(9)]
        game = {"names": [["Raptors"], ["Celtics"]], "start": "2026-12-27T23:00Z"}
        found = games.game_channels(game, many, "nba", datetime(2026, 12, 27, 17, 0, tzinfo=timezone.utc))
        self.assertEqual(len(found), 6)

    def test_schedule_by_the_day(self):
        asked, kept = [], games.get_json
        self.addCleanup(setattr, games, "get_json", kept)
        games.get_json = lambda url, timeout: asked.append(url) or {"events": [PANTHERS]}
        now = datetime(2026, 12, 28, 2, 0, tzinfo=timezone.utc)
        self.assertEqual(len(games.fetch_schedule("nhl", now)), 1)
        self.assertEqual([url[-8:] for url in asked], ["20261226", "20261227", "20261228"])
        games.fetch_schedule("nfl", now)
        self.assertEqual(len(asked), 4)
        self.assertTrue(asked[3].endswith("/football/nfl/scoreboard"))

    def test_college_schedule(self):
        def college(code, short, location):
            return {"team": {"abbreviation": code, "name": "Cats", "shortDisplayName": short, "location": location}}
        def bowl(number, away, home, **more):
            return {"id": number, "date": "2026-12-28T18:00Z", "status": {"type": {"state": "pre"}}, "competitions": [{
                "competitors": [{"homeAway": "away", **away}, {"homeAway": "home", **home}], **more}]}
        cowboys, tbd = college("OKST", "Oklahoma St", "Oklahoma State"), college("TBD", "TBD", "TBD")
        texas = college("TEX", "Texas", "Texas")
        found = games.parse_schedule({"events": [
            bowl("1", cowboys, texas, neutralSite=True, broadcasts=[
                {"market": "home", "names": ["Local"]}, {"market": "national", "names": ["ESPN"]}]),
            bowl("2", tbd, tbd)]}, "ncaaf")
        self.assertEqual([(g["title"], g["networks"]) for g in found], [("Oklahoma St vs Texas", ["ESPN"])])
        self.assertEqual(found[0]["names"][0], ["Oklahoma St", "Oklahoma State"])
        self.assertEqual(found[0]["full"], ["Oklahoma State Cats", "Texas Cats"])

    def test_full_names_for_the_search(self):
        self.assertEqual(games.full_name({"abbreviation": "PIT", "name": "Steelers", "location": "Pittsburgh",
                                          "displayName": "Pittsburgh Steelers"}), "Pittsburgh Steelers")
        self.assertEqual(games.full_name({"abbreviation": "PIT", "name": "Steelers"}), "Steelers")
        self.assertEqual(games.full_name({"abbreviation": "PIT"}), "PIT")

    def test_more_networks(self):
        lineup = [{"number": str(n), "name": name} for n, name in enumerate((
            "THE BIG BANG THEORY", "ACCORDING TO JIM", "TNT HD", "TBS HD", "CW PITTSBURGH", "MLB NETWORK (US)", "ESPN U HD",
            "NHL NETWORK", "USA NETWORK 4K", "ESPN HD"))]
        for network, number in {"TNT": 2, "TBS": 3, "CW": 4, "MLB Net": 5, "ESPNU": 6, "NHL Net": 7, "USA Net": 8, "ESPN": 9}.items():
            found = games.network_channels({"networks": [network]}, lineup)
            self.assertEqual([o["path"] for o in found], [f"/auto/v{number}"], network)

    def test_only_sports_with_a_game_for_each_area_warn_about_it(self):
        lineup = [{"number": "9", "name": "FOX 53"}]
        warns = {sport: games.network_channels({"networks": ["Fox"]}, lineup, sport)[0]["other_game"] for sport in games.LEAGUES}
        self.assertEqual(warns, {"nfl": True, "ncaaf": False, "nba": False, "nhl": False, "mlb": True})


if __name__ == "__main__":
    unittest.main()
