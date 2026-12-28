"""The row "Because you watched": titles like the last thing somebody finished."""

import logging
import threading
import time

from movies import FINISHED_PART

logger = logging.getLogger("uvicorn.error")
FRESH_SECONDS = 12 * 3600
RETRY_SECONDS = 600         # after a failure
LOOK_BACK = 5               # finished titles to try, the latest first
FEWEST = 3                  # a shorter row isn't worth its place


class Because:
    """Works in the background, so the home screen never waits for it."""

    def __init__(self, store, cast, one):
        self.store, self.cast, self.one = store, cast, one      # one(base, kind, number, person) is a title of ours
        self.lock = threading.Lock()
        self.made, self.working = {}, set()

    def row(self, base, person, suits=lambda kind, number: True):
        """The row for a person and whether one is on its way. The row before stays until the new one is there."""
        finished = self.store.finished(person, FINISHED_PART)
        last = finished[:LOOK_BACK]
        if not (self.cast.key and base and last):
            return None, False
        key = (base, self.store.settings()["language"], tuple(last))
        with self.lock:
            made = self.made.get(person)
            if not made or made["key"] != key or time.monotonic() > made["until"]:
                if person not in self.working:
                    self.working.add(person)
                    threading.Thread(target=self._make, args=(key, person, suits), daemon=True).start()
            waiting = person in self.working and not made
        seen = set(finished)
        titles = [t for t in made["titles"] if (t["kind"], t["id"]) not in seen and suits(t["kind"], t["id"])] if made else []
        return ({"name": made["name"], "titles": titles} if len(titles) >= FEWEST else None), waiting

    def _make(self, key, person, suits):
        base, _, last = key
        name, titles, keep = "", [], FRESH_SECONDS
        try:
            for kind, number in last:
                title = self.one(base, kind, number, person) if suits(kind, number) else None
                found = self.cast.like(base, kind, title) if title else []
                found = [t for t in found if (t["kind"], t["id"]) not in last and suits(t["kind"], t["id"])]
                if len(found) >= FEWEST:
                    name, titles = f"Because you watched {title['title']}", found
                    break
        except Exception as exc:        # the message can hold the key
            logger.warning("Titles like the last one watched failed: %s", type(exc).__name__)
            keep = RETRY_SECONDS
        with self.lock:
            before = self.made.get(person)
            if keep == RETRY_SECONDS and before:
                name, titles = before["name"], before["titles"]
            self.made[person] = {"key": key, "until": time.monotonic() + keep, "name": name, "titles": titles}
            self.working.discard(person)
