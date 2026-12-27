"""This week's NFL games, matched to the channels that can show them."""

import json
import logging
import re
import threading
import time
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from store import STATION_NETWORKS

logger = logging.getLogger("uvicorn.error")
SCHEDULE_URL = "https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard"
EASTERN = ZoneInfo("America/New_York")   # provider channel names use Eastern dates
FRESH_SECONDS = 60
LONGEST_GAME = timedelta(hours=5)
MAX_BYTES = 10_000_000
MONTHS = ("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

# Schedule network name: (what the channel name must have, what rules it out).
NETWORKS = {
    "Fox": (r"\bFOX\b", r"\b(NEWS|BUSINESS|SPORTS?|SOCCER|DEPORTES|NATION|WEATHER)\b"),
    "CBS": (r"\bCBS\b", r"\b(NEWS|SPORTS?)\b"),
    "NBC": (r"\bNBC\b", r"\b(NEWS|SPORTS?|GOLF)\b"),
    "ABC": (r"\bABC\b", r"\bNEWS\b"),
    "ESPN": (r"^ESPN( U?HD)?$", None),
    "ESPN2": (r"^ESPN ?2\b", None),
    "NFL Net": (r"\bNFL NET(WORK)?\b", r"\bALT\b"),
}
REGIONAL = ("Fox", "CBS")   # these show a different game in each area


def get_json(url, timeout):
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read(MAX_BYTES))


def fetch_schedule():
    return parse_schedule(get_json(SCHEDULE_URL, 8))


def fetch_search(base, words):
    """IPTV Manager's matches. The first search after a playlist refresh takes about 10 s."""
    query = urllib.parse.urlencode({"search": words, "limit": 100})
    return get_json(f"{base}/api/tv/channels?{query}", 30)["channels"]


def parse_schedule(data):
    games = []
    for event in data["events"]:
        try:
            match = event["competitions"][0]
            parse_start(event["date"])
            teams = {t["homeAway"]: t["team"] for t in match["competitors"]}
            games.append({
                "id": str(event["id"]),
                "start": event["date"],
                "state": event["status"]["type"]["state"],
                "away": teams["away"]["name"], "home": teams["home"]["name"],
                "teams": [teams["away"]["abbreviation"], teams["home"]["abbreviation"]],
                "networks": [n for b in match.get("broadcasts") or [] for n in b.get("names") or []],
            })
        except (KeyError, IndexError, TypeError, ValueError) as exc:
            logger.warning("Skipped a game in the schedule: %r", exc)
    return games


def parse_start(text):
    start = datetime.fromisoformat(text.replace("Z", "+00:00"))
    return start if start.tzinfo else start.replace(tzinfo=timezone.utc)


def named_day(name):
    """The (month, day) in a channel name such as "12/26 8pm" or "Dec 27 13:00", else None."""
    found = re.search(r"\b(\d{1,2})/(\d{1,2})\b", name)
    if found:
        return int(found[1]), int(found[2])
    found = re.search(rf"\b({'|'.join(MONTHS)})[a-z]* (\d{{1,2}})\b", name, re.IGNORECASE)
    return (MONTHS.index(found[1].lower()) + 1, int(found[2])) if found else None


def game_channels(game, channels):
    """The provider's channels for this game, best first."""
    day = parse_start(game["start"]).astimezone(EASTERN)
    ranked = []
    for channel in channels:
        name = channel["name"]
        words = re.findall(r"\w+", name.lower())
        if not words or words[0] != "nfl" or not {game["away"].lower(), game["home"].lower()} <= set(words):
            continue
        if named_day(name) not in (None, (day.month, day.day)):
            continue   # the same teams on another day
        plain = re.match(r"NFL\s*\|", name) is not None
        ranked.append(((not plain, "4k" in words), {
            "label": "4K game channel" if "4k" in words else "Game channel" if plain else re.split(r"[:|]", name)[0].strip(),
            "path": f"/api/tv/channels/{channel['id']}/stream",
            "other_game": False,
        }))
    return [option for _, option in sorted(ranked, key=lambda r: r[0])]


def network_channels(game, lineup):
    options = []
    for network in game["networks"]:
        wanted, unwanted = NETWORKS.get(network, (None, None))
        for channel in lineup if wanted else ():
            name = channel["name"].upper()
            if re.search(wanted, name) and not (unwanted and re.search(unwanted, name)):
                options.append({
                    "label": channel["name"],
                    "path": f"/auto/v{channel['number']}",
                    "other_game": network in REGIONAL,
                })
                break
    return options


def station_network(name):
    """The network an antenna channel's name gives away, such as "FOX" or "CBS 19", else None."""
    for network in STATION_NETWORKS:
        wanted, unwanted = NETWORKS[network]
        if re.search(wanted, name.upper()) and not re.search(unwanted, name.upper()):
            return network
    return None


def antenna_channels(game, stations):
    """Every antenna channel on the game's network. Two cities' stations can show different games."""
    return [{
        "key": s["key"], "number": s["number"], "name": s["name"], "url": s["url"], "preset": s["preset"],
        "other_game": s["network"] in REGIONAL,
    } for s in stations if s["network"] in game["networks"]]


class Games:
    def __init__(self, store, schedule=fetch_schedule, search=fetch_search, now=lambda: datetime.now(timezone.utc)):
        self.store, self.schedule, self.search, self.now = store, schedule, search, now
        self.lock = threading.Lock()
        self.at = None
        self.base = None
        self.found = ([], None)

    def nfl(self, base, lineup, teams, stations=()):
        """The games still to play or on now: chosen teams first, then live, then by start."""
        with self.lock:
            if self.at is None or self.base != base or time.monotonic() - self.at > FRESH_SECONDS:
                self.found = self._look(base, lineup)
                self.at, self.base = time.monotonic(), base
            games, problem = self.found
        games = [{**g, "mine": any(t in teams for t in g["teams"]), "antenna": antenna_channels(g, stations)} for g in games]
        games.sort(key=lambda g: (not g["mine"], not g["live"], g["start"]))
        return {"games": games, "problem": problem}

    def _look(self, base, lineup):
        problem = None
        try:
            rows = self.schedule()
            self.store.cache_put("nfl", rows)
            fresh = True
        except Exception as exc:
            logger.warning("NFL schedule failed: %r", exc)
            rows, fresh = self.store.cache_get("nfl") or [], False
            problem = "The game schedule is not answering, so times may be old" if rows else \
                "The game schedule is not answering"
        now = self.now()
        games = []
        searching = bool(base)
        if not base:
            problem = "IPTV Manager\u2019s address is not set"
        for game in rows:
            start = parse_start(game["start"])
            if game["state"] == "post" or (not fresh and now - start > LONGEST_GAME):
                continue
            channels = []
            if searching:
                try:
                    channels = self.search(base, f"NFL {game['away']} {game['home']}")
                except Exception as exc:
                    logger.warning("Game channel search failed: %r", exc)
                    searching = False   # don't wait for the same failure once per game
                    problem = "IPTV Manager is not answering"
            games.append({
                "id": game["id"], "title": f"{game['away']} at {game['home']}", "start": game["start"],
                "live": game["state"] == "in" or (not fresh and start <= now),
                "teams": game["teams"], "networks": game["networks"],
                "options": game_channels(game, channels) + network_channels(game, lineup),
            })
        return games, problem
