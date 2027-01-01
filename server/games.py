"""The next games in each sport, matched to the channels that can show them."""

import json
import logging
import re
import threading
import time
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from inside import reach
from store import SPORTS, STATION_NETWORKS

logger = logging.getLogger("uvicorn.error")
SCHEDULE_URL = "https://site.api.espn.com/apis/site/v2/sports"
LEAGUES = {     # by sport: its place in the schedule, and whether that is asked for by the day or gives a week or more
    "nfl": ("football/nfl", False),
    "ncaaf": ("football/college-football", False),
    "nba": ("basketball/nba", True),
    "nhl": ("hockey/nhl", True),
    "mlb": ("baseball/mlb", True),
}
SPORT_WORDS = { # a channel name with another sport's word is not this game: Jets and Panthers play in two sports
    "nfl": {"nfl"}, "ncaaf": {"ncaaf", "football", "cfb"}, "nba": {"nba", "basketball"}, "nhl": {"nhl", "hockey"},
    "mlb": {"mlb", "baseball"}, "": {"ncaab", "ncaaw", "wnba", "ahl", "soccer", "lacrosse", "softball", "volleyball", "women", "womens"},
}
EASTERN = ZoneInfo("America/New_York")   # provider channel names use Eastern dates
FRESH_SECONDS = 60
LONGEST_GAME = timedelta(hours=5)
DAYS_AHEAD = 7                  # the college schedule holds every bowl game
MOST_OPTIONS = 6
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
    "ESPNU": (r"^ESPN ?U( HD)?$", None),
    "NFL Net": (r"\bNFL NET(WORK)?\b", r"\bALT\b"),
    "NHL Net": (r"\bNHL NET(WORK)?\b", None),
    "MLB Net": (r"\bMLB NET(WORK)?\b", None),
    "NBA TV": (r"\bNBA ?TV\b", None),
    "CBSSN": (r"\bCBS SPORTS NET(WORK)?\b", None),
    "TNT": (r"^TNT\b", r"\bSPORTS?\b"),
    "TBS": (r"^TBS\b", None),
    "CW": (r"\bCW\b", None),
    "USA Net": (r"^USA NET(WORK)?\b", None),
}
REGIONAL = ("Fox", "CBS")   # these show a different game in each area...
REGIONAL_SPORTS = ("nfl", "mlb")    # ...in these sports
INTO_GAME = timedelta(minutes=30)   # what a station lists this long after the start is its game, not the show before it
FOREIGN = "SE|NO|DK|FI|IS|NL|DE|FR|ES|IT|PL|PT|BR"   # as in "(SE)", or at the end: ":TeliaPlay SE  16"
FOREIGN_SERVICES = "Ruutu|VG"       # these end a channel name without a country


def get_json(url, timeout):
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read(MAX_BYTES))


def fetch_schedule(sport, now):
    """The games around now. By the day it is yesterday too, for a game that runs past midnight."""
    path, by_day = LEAGUES[sport]
    url = f"{SCHEDULE_URL}/{path}/scoreboard"
    if not by_day:
        return parse_schedule(get_json(url + ("?groups=80&limit=200" if sport == "ncaaf" else ""), 8), sport)
    today = now.astimezone(EASTERN).date()
    days = (today + timedelta(days=n) for n in (-1, 0, 1))
    found = [parse_schedule(get_json(f"{url}?dates={day:%Y%m%d}", 8), sport) for day in days]
    return list({game["id"]: game for games in found for game in games}.values())


def fetch_search(base, words):
    """IPTV Manager's matches. The first search after a playlist refresh takes about 10 s."""
    query = urllib.parse.urlencode({"search": words, "limit": 100})
    return get_json(reach(f"{base}/api/tv/channels?{query}"), 30)["channels"]


def team_names(team, sport):
    """What to call a team, then the other names a channel may use. Colleges go by the place, not the mascot."""
    names = (team["shortDisplayName"], team["location"]) if sport == "ncaaf" else (team["name"],)
    return list(dict.fromkeys(names))


def full_name(team):
    """The place and the name, such as "Pittsburgh Steelers", so a viewer can search for either."""
    parts = team.get("displayName") or " ".join(filter(None, (team.get("location"), team.get("name"))))
    return parts or team["abbreviation"]


def parse_schedule(data, sport="nfl"):
    games = []
    for event in data["events"]:
        try:
            match = event["competitions"][0]
            parse_start(event["date"])
            teams = {t["homeAway"]: t["team"] for t in match["competitors"]}
            away, home = (team_names(teams[side], sport) for side in ("away", "home"))
            codes = [teams["away"]["abbreviation"], teams["home"]["abbreviation"]]
            if codes == ["TBD", "TBD"]:
                continue
            games.append({
                "id": str(event["id"]),
                "start": event["date"],
                "state": event["status"]["type"]["state"],
                "title": f"{away[0]} {'vs' if match.get('neutralSite') and sport == 'ncaaf' else 'at'} {home[0]}",
                "names": [away, home],
                "full": [full_name(teams["away"]), full_name(teams["home"])],
                "teams": codes,
                "networks": [n for b in match.get("broadcasts") or [] if b.get("market", "national") == "national"
                             for n in b.get("names") or []],
            })
        except (KeyError, IndexError, TypeError, ValueError) as exc:
            logger.warning("Skipped a game in the schedule: %r", exc)
    return games


def parse_start(text):
    start = datetime.fromisoformat(text.replace("Z", "+00:00"))
    return start if start.tzinfo else start.replace(tzinfo=timezone.utc)


def named_day(name):
    """The (month, day) in a channel name such as "12/26 8pm", "Dec 27 13:00", "27 Dec 14:30" or "2026-12-27", else None."""
    found = re.search(r"\b(20\d\d)-(\d\d)-(\d\d)\b", name)
    if found:
        return int(found[2]), int(found[3])
    found = re.search(r"\b(\d\d)-(\d\d)-(20\d\d)\b(?:\D+(\d\d):(\d\d))?", name)
    if found:
        day, month, year, hour, minute = (int(part or 0) for part in found.groups())
        try:
            # These say GMT, but the times are Central European. Take them to Eastern.
            eastern = datetime(year, month, day, hour, minute) - timedelta(hours=6 if found[4] else 0)
        except ValueError:
            return None
        return eastern.month, eastern.day
    found = re.search(r"\b(\d{1,2})/(\d{1,2})\b", name)
    if found:
        return int(found[1]), int(found[2])
    months = "|".join(MONTHS)
    found = re.search(rf"\b(\d{{1,2}}) ({months})[a-z]* \d\d:\d\d", name, re.IGNORECASE)
    if found:
        return MONTHS.index(found[2].lower()) + 1, int(found[1])
    found = re.search(rf"\b({months})[a-z]* (\d{{1,2}})\b", name, re.IGNORECASE)
    return (MONTHS.index(found[1].lower()) + 1, int(found[2])) if found else None


def search_words(game, sport):
    """IPTV Manager wants every word in the name, so ask only for those that all of a team's names share."""
    out = ["NFL"] if sport == "nfl" else []
    for names in game["names"]:
        shared = [word for word in names[0].split() if all(word in name.split() for name in names)]
        out += shared or [names[-1]]
    return " ".join(out)


def words_in(text):
    return re.findall(r"\w+", text.lower())


def right_sport(sport, name):
    words = words_in(name)
    if sport == "nfl":
        return words[:1] == ["nfl"]
    title = re.sub(r"\|\s*[A-Z]{2}:[^|]*$", "", name)     # a game can be on "US: SOCCER PPV 61"
    others = set().union(*(found for key, found in SPORT_WORDS.items() if key != sport))
    if others & set(words_in(title)):
        return False
    return sport != "ncaaf" or bool(SPORT_WORDS[sport] & set(words))    # college names say little on their own


def in_english(name):
    """Leave out other countries' channels and the copies in other languages."""
    countries = re.findall(r"(?:^|\|)\s*([A-Z]{2}):", name)
    if any(country not in ("US", "CA", "UK") for country in countries) or re.search(rf"\((ESP|{FOREIGN})\)", name):
        return False
    if re.search(r"\b(French|Spanish) Language\b", name, re.IGNORECASE):
        return False
    return not re.search(rf":\s*([^:|]*\b({FOREIGN})|{FOREIGN_SERVICES})\s*\d*\s*$", name)


def channel_label(sport, name):
    """The part of a long channel name that tells it from the others."""
    if re.match(rf"({sport}|nfl)\s*\d*\s*[|:]", name, re.IGNORECASE):
        return "4K game channel" if "4k" in words_in(name) else "Game channel"
    found = re.match(r"US \((.+?) \d+\)", name)
    if found:
        side = re.search(r"\(([^()]+ Broadcast)\)", name)
        return f"{found[1]}, {side[1]}" if side else found[1]
    parts = [part.strip() for part in re.split(r"[:|]", name) if part.strip()]
    if re.search(r"\b(vs?|at)\b|@", parts[0], re.IGNORECASE) or parts[0].lower() in ("next", "live", "now"):
        return " ".join(parts[-1].split())
    return parts[0]


def game_channels(game, channels, sport="nfl", now=None):
    """The provider's channels for this game, best first."""
    day = parse_start(game["start"]).astimezone(EASTERN)
    today = now.astimezone(EASTERN).date() if now else None
    ranked = []
    for channel in channels:
        name = channel["name"]
        words = set(words_in(name))
        if not right_sport(sport, name) or not in_english(name) or re.match(r"\s*ended\b", name, re.IGNORECASE):
            continue
        if not all(any(set(words_in(alias)) <= words for alias in names) for names in game["names"]):
            continue
        named = named_day(name)
        if named not in (None, (day.month, day.day)):
            continue   # the same teams on another day
        if named is None and LEAGUES[sport][1] and day.date() != today:
            continue   # the same teams can play two days in a row, and a name without a day means today
        label = channel_label(sport, name)
        kind = 0 if label == "Game channel" else 1 if label == "4K game channel" else 3 if "8K EXCLUSIVE" in name else 2
        ranked.append((kind, {
            "label": label,
            "path": f"/api/tv/channels/{channel['id']}/stream",
            "other_game": False,
        }))
    return [option for _, option in sorted(ranked, key=lambda r: r[0])][:MOST_OPTIONS]


def network_channels(game, lineup, sport="nfl"):
    options = []
    for network in game["networks"]:
        wanted, unwanted = NETWORKS.get(network, (None, None))
        for channel in lineup if wanted else ():
            name = channel["name"].upper()
            if re.search(wanted, name) and not (unwanted and re.search(unwanted, name)):
                options.append({
                    "label": channel["name"],
                    "path": f"/auto/v{channel['number']}",
                    "other_game": network in REGIONAL and sport in REGIONAL_SPORTS,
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


def antenna_channels(game, stations, sport="nfl"):
    """Every antenna channel on the game's network. Two cities' stations can show different games."""
    return [{
        "key": s["key"], "number": s["number"], "name": s["name"], "url": s["url"], "preset": s["preset"],
        "other_game": s["network"] in REGIONAL and sport in REGIONAL_SPORTS,
    } for s in stations if s["network"] in game["networks"]]


def names_both(names, words):
    """Whether both teams are in these words, by any of their names."""
    return all(any(set(words_in(alias)) <= words for alias in team) for team in names)


def shows_game(shows, start, names, others, sport, sure):
    """Whether a station's listings have this game: True, False, or None when they don't say.

    "others" holds the team names of the other games in the schedule. "sure" is for listings that are certain to
    be this station's own: only then does a show that is no game at all count against it.
    """
    at = (start + INTO_GAME).timestamp()
    show = next((s for s in shows if s["start"] <= at < s["end"]), None)
    if show is None:
        return None
    words = set(words_in(f"{show['title']} {show['episode']} {show['about']}"))
    if names_both(names, words):
        return True
    if any(names_both(other, words) for other in others):
        return False
    # "NFL Football" can be any game. A show that names neither the sport nor a team is no game at all.
    return None if not sure or (SPORT_WORDS[sport] | {"football"}) & words or any(set(words_in(alias)) <= words for team in names for alias in team) else False


class Games:
    def __init__(self, store, schedule=fetch_schedule, search=fetch_search, now=lambda: datetime.now(timezone.utc)):
        self.store, self.schedule, self.search, self.now = store, schedule, search, now
        self.locks = {sport: threading.Lock() for sport in LEAGUES}
        # By sport: (when it was made, IPTV Manager's address, games, problem, teams with a game today, team names by game).
        self.kept = {}
        self.listed = {sport: {} for sport in LEAGUES}     # what listings said, by (game, channel): they end before a long game does

    def list(self, sport, base, lineup, teams, stations=(), listings=None):
        """The games still to play or on now: chosen teams first, then live, then by start.

        "listings" is what is on, by channel number, for "antenna" and "manager". It tells which game a
        station shows where each area gets its own.
        "idle" is the chosen teams with no game today, not even one that is over.
        """
        with self.locks[sport]:
            at, for_base, games, problem, today, names = self.kept.get(sport) or (None, None, [], None, None, {})
            if at is None or for_base != base or time.monotonic() - at > FRESH_SECONDS:
                games, problem, today, names = self._look(sport, base, lineup)
                self.kept[sport] = (time.monotonic(), base, games, problem, today, names)
                self.listed[sport] = {key: told for key, told in self.listed[sport].items() if key[0] in names}
            games = [{**g, "mine": any(t in teams for t in g["teams"]),
                      **self._by_listings(sport, g, names, antenna_channels(g, stations, sport), listings or {})} for g in games]
        games.sort(key=lambda g: (not g["mine"], not g["live"], g["start"]))
        idle = [] if today is None else [SPORTS[sport]["teams"][t] for t in teams if t not in today]
        return {"games": games, "problem": problem, "idle": sorted(idle)}

    def _by_listings(self, sport, game, names, antenna, listings):
        """The game's antenna channels and options, with what the listings say about the ones marked "other_game".

        A channel listed with this game goes first and loses its mark. One listed with something else is left out.
        """
        start, others = parse_start(game["start"]), [pair for number, pair in names.items() if number != game["id"]]

        def told(source, number):
            key = game["id"], source, number
            says = shows_game(listings.get(source, {}).get(number, ()), start, names[game["id"]], others, sport,
                              sure=source == "antenna")     # a provider channel can be matched to the wrong listings
            if says is None:
                return self.listed[sport].get(key)
            self.listed[sport][key] = says
            return says

        def sorted_out(source, channels, number):
            sure, rest = [], []
            for channel in channels:
                says = told(source, number(channel)) if channel["other_game"] else None
                if says:
                    sure.append({**channel, "other_game": False})
                elif says is None:
                    rest.append(channel)
            return sure, rest

        sure, rest = sorted_out("antenna", antenna, lambda c: c["number"])
        first, then = sorted_out("manager", game["options"], lambda c: c["path"].removeprefix("/auto/v"))
        return {"antenna": sure or rest, "options": first + then}

    def _look(self, sport, base, lineup):
        problem, now, kept = None, self.now(), f"games-{sport}"
        try:
            rows = self.schedule(sport, now)
            self.store.cache_put(kept, rows)
            fresh = True
        except Exception as exc:
            logger.warning("%s schedule failed: %r", sport, exc)
            rows, fresh = self.store.cache_get(kept) or [], False
            problem = "The game schedule is not answering, so times may be old" if rows else \
                "The game schedule is not answering"
        day = now.astimezone(EASTERN).date()
        today = {t for g in rows if g["state"] == "in" or parse_start(g["start"]).astimezone(EASTERN).date() == day
                 for t in g["teams"]} if fresh else None       # an old schedule can't tell
        games = []
        searching = bool(base)
        if not base:
            problem = "IPTV Manager\u2019s address is not set"
        for game in rows:
            start = parse_start(game["start"])
            if game["state"] == "post" or (not fresh and now - start > LONGEST_GAME):
                continue
            if sport == "ncaaf" and start - now > timedelta(days=DAYS_AHEAD):
                continue
            channels = []
            if searching:
                try:
                    channels = self.search(base, search_words(game, sport))
                except Exception as exc:
                    logger.warning("Game channel search failed: %r", exc)
                    searching = False   # don't wait for the same failure once per game
                    problem = "IPTV Manager is not answering"
            games.append({
                "id": game["id"], "title": game["title"], "start": game["start"],
                "full": game.get("full") or [],        # a schedule saved by an older version has none
                "live": game["state"] == "in" or (not fresh and start <= now),
                "teams": game["teams"], "networks": game["networks"],
                "options": game_channels(game, channels, sport, now) + network_channels(game, lineup, sport),
            })
        return games, problem, today, {g["id"]: g["names"] for g in rows}
