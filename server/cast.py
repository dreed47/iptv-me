"""Who plays in a movie or series, what else each person was in, and which titles are like it. From TMDB, as far as it knows."""

import logging
import re
import threading
import time
import unicodedata
import urllib.error
from datetime import date

from streaming import KINDS, fetch_tmdb, find_titles, picture, title_of

logger = logging.getLogger("uvicorn.error")
FRESH_SECONDS = 6 * 3600
KEEP = 300                      # answers to remember
REGULARS = 7                    # one line on the TV, above an episode's guest stars
CAST = 70
BEST = 14
ROLES = 200
LIKE = 20
SEASONS_AT_ONCE = 5             # in one question to TMDB, which allows 20 but then answers with megabytes
SEASONS_TO_SEARCH = 30          # for an episode by its name, the newest first
SAME_NAME = 3                   # titles with one name to choose from
MOVIE_SECONDS = 75 * 60         # a shorter slot in the listings isn't a movie
SHARED_WORDS = 2                # one word in common can be chance
FOUND = 30
NO_NAME = re.compile(r"(episode\s*)?\d*", re.IGNORECASE)
NOT_ACTING = {10763, 10767}     # news and talk shows
AS_THEMSELVES = re.compile(r"\b(self|himself|herself|themselves|archive footage)\b", re.IGNORECASE)


def plain(title):
    """The title without accents, signs and capitals, so two ways to write it are the same."""
    text = unicodedata.normalize("NFKD", (title or "").replace("&", " and ").replace("'", "").replace("’", ""))
    return " ".join(re.sub(r"[\W_]+", " ", "".join(c for c in text if not unicodedata.combining(c)).lower()).split())


def file_name(address):
    return (address or "").rsplit("/", 1)[-1]


def matches(results, title, year):
    """The TMDB titles with exactly this name, the best one first."""
    names = ("title", "name", "original_title", "original_name")
    fits = []
    for place, item in enumerate(results):
        if plain(title) not in {plain(item.get(name)) for name in names if item.get(name)}:
            continue
        released = (item.get("release_date") or item.get("first_air_date") or "")[:4]
        off = abs(int(released) - int(year)) if released and year else 0
        if off <= 1:
            fits.append((off, place, item))
    return [item for _, _, item in sorted(fits, key=lambda fit: fit[:2])]


def pick_match(results, title, year, poster=""):
    """The TMDB title that is this one, or None. A wrong cast is worse than no cast."""
    if poster:
        same = next((r for r in results if r.get("poster_path") and file_name(r["poster_path"]) == file_name(poster)), None)
        if same:
            return same
    return next(iter(matches(results, title, year)), None)


def words(text):
    return {word for word in plain(text).split() if len(word) > 4}


def people_of(rows):
    """Each person once, with all the characters they play."""
    people = {}
    for row in rows:
        roles = [role.get("character") for role in row.get("roles") or []] or [row.get("character")]
        person = people.setdefault(row["id"], {
            "id": str(row["id"]), "name": row.get("name") or "", "photo": picture(row.get("profile_path"), "w185"), "characters": [],
        })
        person["characters"] += [r for r in roles if r and r not in person["characters"]]
    return [
        {"id": p["id"], "name": p["name"], "photo": p["photo"], "character": " / ".join(p["characters"][:2])}
        for p in people.values() if p["name"]
    ]


def sections(regulars, guests):
    """The faces in groups. With an episode, its guest stars come right after the main cast."""
    if not guests:
        groups = [("Cast", regulars[:CAST])]
    else:
        known = {p["id"] for p in guests}
        regulars = [p for p in regulars if p["id"] not in known]
        groups = [("Cast", regulars[:REGULARS]), ("Guest stars in this episode", guests[:CAST]), ("More cast", regulars[REGULARS:CAST])]
    return [{"name": name, "people": people} for name, people in groups if people]


def age_of(born, died, today):
    """Age in years, or age at death. None when the birthday isn't known."""
    try:
        start, end = date.fromisoformat(born or ""), date.fromisoformat(died) if died else today
    except ValueError:
        return None
    return end.year - start.year - ((end.month, end.day) < (start.month, start.day))


def fame(role):
    """How likely people know someone from this: many votes for the title, and a real part in it."""
    votes = role.get("vote_count") or 0
    if role["media_type"] == "tv":
        return votes * 3 * min(role.get("episode_count") or 1, 20) / 20     # series get fewer votes than movies
    order = role.get("order")
    return votes / (1 + (20 if order is None else order) / 4)


def roles_of(credits):
    """Acting roles, best known first. The same title comes once, with all the characters."""
    kinds = {path: kind for kind, (path, _) in KINDS.items()}
    roles = {}
    for item in credits:
        kind = kinds.get(item.get("media_type"))
        if not kind or item.get("adult") or NOT_ACTING & set(item.get("genre_ids") or []):
            continue
        character = item.get("character") or ""
        if AS_THEMSELVES.search(character):
            continue
        role = {**title_of(kind, item, {}), "tmdb": item["id"], "characters": [character] if character else [], "fame": fame(item)}
        if not role["title"]:
            continue
        same = roles.setdefault((kind, item["id"]), role)
        if same is not role:
            same["characters"] += [c for c in role["characters"] if c not in same["characters"]]
            same["fame"] = max(same["fame"], role["fame"])
    ranked = sorted(roles.values(), key=lambda role: role["fame"], reverse=True)[:ROLES]
    return [
        {**{k: v for k, v in role.items() if k not in ("characters", "fame")}, "character": " / ".join(role["characters"][:2])}
        for role in ranked
    ]


def blank(episode):
    """True when the provider says little about an episode."""
    return not episode.get("plot") or bool(NO_NAME.fullmatch((episode.get("name") or "").strip()))


def filled(episode, known):
    """The episode with TMDB's words where the provider has none."""
    more = known.get((episode["season"], episode["number"]))
    if not more:
        return episode
    name = episode.get("name") or ""
    return {
        **episode,
        "name": more["name"] if more["name"] and NO_NAME.fullmatch(name.strip()) else name,
        "plot": episode.get("plot") or more["plot"],
        "picture": episode.get("picture") or more["picture"],
    }


class Cast:
    def __init__(self, store, key, tmdb=fetch_tmdb, find=find_titles):
        self.store, self.key, self.tmdb, self.find = store, key, tmdb, find
        self.lock = threading.Lock()
        self.answers = {}

    def _once(self, key, work):
        """Remember an answer for some hours. A failure isn't remembered."""
        with self.lock:
            at, answer = self.answers.get(key, (None, None))
        if at is not None and time.monotonic() - at < FRESH_SECONDS:
            return answer
        answer = work()
        with self.lock:
            self.answers.pop(key, None)
            self.answers[key] = (time.monotonic(), answer)
            for old in list(self.answers)[:-KEEP]:
                del self.answers[old]
        return answer

    def _ask(self, path, **query):
        """One answer from TMDB, or {} for something it doesn't have."""
        query["language"] = self.store.settings()["language"]

        def work():
            try:
                return self.tmdb(self.key, path, query)
            except urllib.error.HTTPError as exc:
                if exc.code == 404:
                    return {}
                raise

        return self._once((path, *sorted(query.items())), work)

    def _number(self, kind, title):
        """TMDB's number for a title of ours, or None."""
        path, _ = KINDS[kind]
        name, year = title["title"], str(title.get("year") or "")
        year = year if re.fullmatch(r"\d{4}", year) else ""
        years = {"primary_release_year" if kind == "movie" else "first_air_date_year": year}
        for query in ([years] if year else []) + [{}]:
            results = self._ask(f"search/{path}", query=name, include_adult="false", **query).get("results") or []
            found = pick_match(results, name, year, title.get("poster"))
            if found:
                return found["id"]
        return None

    def of(self, kind, title, season=None, episode=None):
        """The faces for a title, in groups. Empty when TMDB doesn't have the title."""
        number = self._number(kind, title)
        return self.faces(kind, number, season, episode) if number else []

    def faces(self, kind, number, season=None, episode=None):
        """The same, for a title by its number at TMDB."""
        if kind == "movie":
            return sections(people_of(self._ask(f"movie/{number}/credits").get("cast") or []), [])
        regulars = people_of(self._ask(f"tv/{number}/aggregate_credits").get("cast") or [])
        guests = []
        if season is not None and episode is not None:
            credits = self._ask(f"tv/{number}/season/{season}/episode/{episode}/credits")
            guests = people_of(credits.get("guest_stars") or [])
            here = people_of(credits.get("cast") or [])
            there = {p["id"] for p in here}
            regulars = here + [p for p in regulars if p["id"] not in there]
        return sections(regulars, guests)

    def on_air(self, show):
        """The faces for a show from the TV listings, which hold no year and no number. Empty when it isn't clear what it is."""
        name, _, year = re.fullmatch(r"(.*?)(\s*\((\d{4})\))?", show["title"].strip()).groups()
        told = words(show["about"])

        def named(kind):
            """Titles with this name, first the one whose story is told in the listings."""
            found = matches(self._ask(f"search/{KINDS[kind][0]}", query=name, include_adult="false").get("results") or [], name, year)
            shared = [len(told & words(item.get("overview"))) for item in found]
            ranked = sorted(zip(shared, found), key=lambda pair: -pair[0] if pair[0] >= SHARED_WORDS else 0)
            return [(count, item["id"]) for count, item in ranked[:SAME_NAME]]

        series = named("series")
        if show["episode"]:
            for _, number in series:
                place = self._episode_named(number, show["episode"])
                if place:
                    return self.faces("series", number, *place)
        if show["end"] - show["start"] >= MOVIE_SECONDS and not (show["episode"] and series):
            movies = named("movie")
            if movies and not (series and series[0][0] >= SHARED_WORDS and series[0][0] > movies[0][0]):
                return self.faces("movie", movies[0][1])
        return self.faces("series", series[0][1]) if series else []

    def _episode_named(self, number, name):
        """(season, episode) of the episode with this name, or None."""
        last = self._ask(f"tv/{number}").get("number_of_seasons") or 0
        for newest in range(last, max(0, last - SEASONS_TO_SEARCH), -SEASONS_AT_ONCE):
            known = self._seasons(number, list(range(max(1, newest - SEASONS_AT_ONCE + 1), newest + 1)))
            place = next((place for place, one in known.items() if one["name"] and plain(one["name"]) == plain(name)), None)
            if place:
                return place
        return None

    def lookup(self, text):
        """Movies, series and people whose name fits these words."""
        titles, people = [], []
        kinds = {path: kind for kind, (path, _) in KINDS.items()}
        for item in self._ask("search/multi", query=text, include_adult="false").get("results") or []:
            if item.get("adult"):
                continue
            if item.get("media_type") == "person" and item.get("name"):
                known = [one.get("title") or one.get("name") or "" for one in item.get("known_for") or [] if not one.get("adult")]
                people.append({"id": str(item["id"]), "name": item["name"], "photo": picture(item.get("profile_path"), "w185"),
                               "character": ", ".join([title for title in known if title][:2])})
            elif item.get("media_type") in kinds and (item.get("title") or item.get("name")):
                title = title_of(kinds[item["media_type"]], item, {})
                titles.append({**{k: title[k] for k in ("kind", "title", "year", "poster")}, "tmdb": item["id"]})
        return {"titles": titles[:FOUND], "people": people[:FOUND]}

    def episodes(self, title, seasons):
        """Name, plot and picture of the episodes in these seasons, by (season, episode)."""
        seasons = sorted(seasons)
        number = self._number("series", title) if seasons else None
        known = {}
        for start in range(0, len(seasons) if number else 0, SEASONS_AT_ONCE):
            known.update(self._seasons(number, seasons[start:start + SEASONS_AT_ONCE]))
        return known

    def season_sizes(self, title):
        """How many episodes each regular season has in all, and how many of them have aired."""
        number = self._number("series", title)
        show = self._ask(f"tv/{number}") if number else {}
        last = show.get("last_episode_to_air") or {}
        sizes = []
        for one in show.get("seasons") or []:
            season, total = one.get("season_number"), one.get("episode_count")
            if not season or not total:
                continue
            aired = total
            if last.get("season_number") is not None and season >= last["season_number"]:
                aired = min(total, last.get("episode_number") or 0) if season == last["season_number"] else 0
            sizes.append({"season": season, "total": total, "aired": aired})
        return sizes

    def _seasons(self, number, seasons):
        language = self.store.settings()["language"]
        parts = [f"season/{season}" for season in seasons]

        def work():
            found = self.tmdb(self.key, f"tv/{number}", {"language": language, "append_to_response": ",".join(parts)})
            return {
                (season, one["episode_number"]): {
                    "name": "" if NO_NAME.fullmatch((one.get("name") or "").strip()) else one["name"],
                    "plot": one.get("overview") or "", "picture": picture(one.get("still_path"), "w300")}
                for season, part in zip(seasons, parts) for one in (found.get(part) or {}).get("episodes") or []
            }

        return self._once(("seasons", number, language, *seasons), work)

    def person(self, base, number):
        """One person with their roles. A role the provider has comes with its number there. None when there is no such person."""
        found = self._ask(f"person/{number}", append_to_response="combined_credits")
        if not found.get("name") or found.get("adult"):
            return None
        roles = roles_of((found.get("combined_credits") or {}).get("cast") or [])
        copies = self._copies(base, roles)
        return {
            "id": number, "name": found["name"], "photo": picture(found.get("profile_path"), "h632"),
            "age": age_of(found.get("birthday"), found.get("deathday"), date.today()),
            "born": (found.get("birthday") or "")[:4], "died": (found.get("deathday") or "")[:4],
            "roles": [
                {**role, "id": copy["id"] if copy else "", "is_4k": bool(copy and copy["is_4k"]),
                 "id_4k": (copy["id_4k"] or "") if copy else "", "added": ""}
                for role, copy in zip(roles, copies)
            ],
        }

    def like(self, base, kind, title):
        """Titles people like who like this one, as far as the provider has them. Raises when nobody can say."""
        number = self._number(kind, title)
        if not number:
            return []
        path, _ = KINDS[kind]
        titles = {}
        for page in (1, 2):
            for item in self._ask(f"{path}/{number}/recommendations", page=page).get("results") or []:
                fits = item["id"] != number and not item.get("adult") and not NOT_ACTING & set(item.get("genre_ids") or [])
                if fits and (item.get("title") or item.get("name")):
                    titles.setdefault(item["id"], title_of(kind, item, {}))
        found = {}
        for one, copy in zip(titles.values(), self._copies(base, list(titles.values()), needed=True)):
            if copy and copy["id"] != title["id"]:
                found.setdefault(copy["id"], {
                    **one, "id": copy["id"], "is_4k": bool(copy["is_4k"]), "id_4k": copy["id_4k"] or "", "added": ""})
        return list(found.values())[:LIKE]

    def _copies(self, base, roles, needed=False):
        """The provider's copy of each title, or None. Without IPTV Manager there are none, or if `needed` it raises."""
        nothing = [None] * len(roles)
        if not base or not roles:
            return nothing
        language = self.store.settings()["language"]
        wanted = [
            {"kind": role["kind"], "title": role["title"][:300], "year": int(role["year"]) if role["year"] else None,
             "service": "", "countries": role["countries"][:20]}
            for role in roles
        ]
        key = ("copies", base, language, *((want["kind"], want["title"], want["year"]) for want in wanted))
        try:
            return self._once(key, lambda: self.find(base, wanted, language))
        except Exception as exc:
            if needed:
                raise
            logger.warning("Finding titles at the provider failed: %s", type(exc).__name__)
            return nothing


def grouped(roles):
    """The best known roles, then the rest with the newest first."""
    best, rest = roles[:BEST], sorted(roles[BEST:], key=lambda role: role["released"], reverse=True)
    return [{"name": name, "titles": titles} for name, titles in (("Best known for", best), ("More roles", rest)) if titles]
