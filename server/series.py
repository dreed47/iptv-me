"""Series picked in IPTV Manager, with their episodes and how far each one was watched."""

import time

from movies import DETAILS, Library, _read, in_progress, tidy_title

DETAILS_FRESH_SECONDS = 12 * 3600       # new episodes show up within half a day
NIGHTLY_HOUR = 5                         # local time
BLANK = {"plot": "", "genres": [], "rating": "", "poster": "", "backdrop": ""}


def fetch_series_list(base):
    return _read(f"{base}/api/tv/series")


def fetch_series(base, number):
    return _read(f"{base}/api/tv/series/{number}")


def last_nightly(now):
    """The latest time the nightly check was due."""
    day = time.localtime(now)
    at = [time.mktime((day.tm_year, day.tm_mon, day.tm_mday - back, NIGHTLY_HOUR, 0, 0, 0, 0, -1)) for back in (0, 1)]
    return at[0] if at[0] <= now else at[1]


def following(episodes, episode_id):
    """The rest of the run after an episode. The regular seasons don't run on into the specials (season 0)."""
    for index, episode in enumerate(episodes):
        if episode["id"] == episode_id:
            special = episode["season"] == 0
            return [ep for ep in episodes[index + 1:] if (ep["season"] == 0) == special]
    return []


def up_next(episodes, places):
    """The episode the big button plays, or None when there is nothing left to watch.

    That is the last one touched if it isn't finished, otherwise the first unwatched one after it.
    """
    touched = [ep for ep in episodes if ep["id"] in places]
    if not touched:
        return episodes[0] if episodes else None
    last = max(touched, key=lambda ep: places[ep["id"]]["updated"])
    place = places[last["id"]]
    if in_progress(place) or not place["watched"]:
        return last
    rest = following(episodes, last["id"])
    return next((ep for ep in rest if not places.get(ep["id"], {}).get("watched")), rest[0] if rest else None)


def code(episode):
    """What stays the same when the provider swaps the file of an episode, which changes its id."""
    return f"{episode['season']}.{episode['number']}"


def new_episodes(episodes, places, found):
    """The ids of the episodes that came in after this person got into the series, until they watch them.

    An older episode that fills a gap isn't new, so only the ones after the furthest one watched count.
    """
    watched = [ep for ep in episodes if places.get(ep["id"], {}).get("watched")]
    if not watched:
        return set()
    since = min(places[ep["id"]]["updated"] for ep in watched)
    done = {code(ep) for ep in watched}
    fresh = set()
    for specials in (False, True):
        run = [ep for ep in episodes if (ep["season"] == 0) == specials]
        furthest = max((i for i, ep in enumerate(run) if code(ep) in done), default=-1)
        fresh |= {ep["id"] for ep in run[furthest + 1:] if found.get(code(ep), 0) > since}
    return fresh


def with_place(episode, place, new=False):
    return {
        **episode,
        "position": round(place["position"]) if in_progress(place) else 0,
        "watched": bool(place and place["watched"]),
        "new": new,
    }


class Series(Library):
    kind = "series"
    keep = tuple(k for k in DETAILS if k != "seconds") + ("episodes",)
    fresh = DETAILS_FRESH_SECONDS

    def _outdated(self, now, ok):
        """New episodes are looked for every night, and whenever Refresh is pressed in IPTV Manager."""
        refreshed = self._refreshed(now)
        return max(refreshed, last_nightly(now)) if ok else refreshed

    def _compare(self, details, before):
        """Note when each episode was first seen, or 0 for those that came with the series.

        An episode stays noted when the provider drops it for a while, so it isn't new when it comes back.
        """
        found = before.get("found") or {code(ep): 0 for ep in before.get("episodes") or []}
        now = time.time() if found else 0
        details["found"] = {**{code(ep): now for ep in details.get("episodes") or []}, **found}

    @staticmethod
    def _row(show, saved, places, listed, away):
        title, year = tidy_title(show["title"], show.get("year"))
        episodes = saved.get("episodes") or []
        coming = up_next(episodes, places)
        updated = max((places[ep["id"]]["updated"] for ep in episodes if ep["id"] in places), default=0)
        found = saved.get("found") or {}
        new = new_episodes(episodes, places, found)
        arrived = max((found[code(ep)] for ep in episodes if ep["id"] in new), default=0)
        touched = max(updated, arrived)
        return {
            **BLANK, "picked": True, **show, "title": title, "year": year,
            **{k: v for k, v in saved.items() if v and k not in ("episodes", "found")},
            "seasons": len({ep["season"] for ep in episodes if ep["season"]}),
            "episode_count": len(episodes),
            "next": with_place(coming, places.get(coming["id"]), coming["id"] in new) if coming else None,
            "watched": touched if coming and touched > away else 0,     # when, for Continue watching. A new episode moves it to the front
            "new": len(new),
            "listed": listed,                          # when, for the watchlist
        }

    def list(self, base, person):
        picked, details, loading = self.picked(base)
        places = {}
        for number, place in self.store.episode_places(person).items():
            places.setdefault(place["series"], {})[number] = place
        listed, away = self.store.watchlist(person, self.kind), self.store.put_away(person, self.kind)
        rows = [
            self._row(show, details.get(show["id"]) or {}, places.get(show["id"], {}), listed.get(show["id"], 0), away.get(show["id"], 0))
            for show in picked
        ]
        rows.sort(key=lambda row: row["title"].lower())
        return {"series": rows, "ok": self.ok, "loading": loading}

    def one(self, base, number, person):
        """One series with all its episodes, or None. Asks for them now if they aren't saved yet."""
        show, saved = self._find(base, number, "episodes")
        if not show:
            return None
        places = self.store.episode_places(person, number)
        episodes = saved.get("episodes") or []
        new = new_episodes(episodes, places, saved.get("found") or {})
        episodes = [with_place(ep, places.get(ep["id"]), ep["id"] in new) for ep in episodes]
        listed = self.store.watchlist(person, self.kind).get(number, 0)
        away = self.store.put_away(person, self.kind).get(number, 0)
        return {**self._row(show, saved, places, listed, away), "episodes": episodes}
