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


def with_place(episode, place):
    return {
        **episode,
        "position": round(place["position"]) if in_progress(place) else 0,
        "watched": bool(place and place["watched"]),
    }


class Series(Library):
    kind = "series"
    keep = tuple(k for k in DETAILS if k != "seconds") + ("episodes",)
    fresh = DETAILS_FRESH_SECONDS

    def _outdated(self, now, ok):
        """New episodes are looked for every night, and whenever Refresh is pressed in IPTV Manager."""
        refreshed = self._refreshed(now)
        return max(refreshed, last_nightly(now)) if ok else refreshed

    @staticmethod
    def _row(show, saved, places):
        title, year = tidy_title(show["title"], show.get("year"))
        episodes = saved.get("episodes") or []
        coming = up_next(episodes, places)
        updated = max((places[ep["id"]]["updated"] for ep in episodes if ep["id"] in places), default=0)
        return {
            **BLANK, "picked": True, **show, "title": title, "year": year,
            **{k: v for k, v in saved.items() if v and k != "episodes"},
            "seasons": len({ep["season"] for ep in episodes if ep["season"]}),
            "episode_count": len(episodes),
            "next": with_place(coming, places.get(coming["id"])) if coming else None,
            "watched": updated if coming else 0,       # when, for Continue watching
        }

    def list(self, base):
        picked, details, loading = self.picked(base)
        places = {}
        for number, place in self.store.episode_places().items():
            places.setdefault(place["series"], {})[number] = place
        rows = [self._row(show, details.get(show["id"]) or {}, places.get(show["id"], {})) for show in picked]
        rows.sort(key=lambda row: row["title"].lower())
        return {"series": rows, "ok": self.ok, "loading": loading}

    def one(self, base, number):
        """One series with all its episodes, or None. Asks for them now if they aren't saved yet."""
        picked, details, _ = self.picked(base)
        show = next((row for row in picked if row["id"] == number), None)
        if not show:
            show = self.elsewhere(number)
            if not show:
                return None
            show = {**show, "picked": False}
        saved = details.get(number) or {}
        if base and not saved.get("episodes") and self.load_one(base, number):
            saved = self.store.details(self.kind)[number]["details"] or {}
        places = self.store.episode_places(number)
        episodes = [with_place(ep, places.get(ep["id"])) for ep in saved.get("episodes") or []]
        return {**self._row(show, saved, places), "episodes": episodes}
