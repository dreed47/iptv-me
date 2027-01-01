"""Search of everything the provider has, not only what is picked."""

import json
import threading
import urllib.parse
import urllib.request
from contextlib import contextmanager

from inside import reach
from movies import MAX_BYTES, tidy_title
from streaming import FIND_TIMEOUT_SECONDS

KEEP = 1000                     # found titles to remember, so one can be opened and played
SHORTEST = 2


def fetch_found(base, kind, text, language):
    query = urllib.parse.urlencode({"kind": kind, "q": text, "language": language})
    with urllib.request.urlopen(reach(f"{base}/api/tv/search?{query}"), timeout=FIND_TIMEOUT_SECONDS) as response:
        return json.loads(response.read(MAX_BYTES))["found"]


class Replaced(Exception):
    """The same viewer typed something newer, so nobody waits for this search."""


class Newest:
    """One search at a time for each viewer. Of those that wait, only the newest goes on.

    Every letter typed on a TV starts a search, and the TV drops the one before without telling the server.
    Without this, the dropped ones pile up in IPTV Manager.
    """

    def __init__(self):
        self.changed = threading.Condition()
        self.busy, self.waiting = set(), {}

    @contextmanager
    def turn(self, key):
        """Wait for the search before this one. Raises Replaced when a newer one comes first."""
        mine = object()
        with self.changed:
            self.waiting[key] = mine
            self.changed.notify_all()
            self.changed.wait_for(lambda: key not in self.busy or self.waiting.get(key) is not mine)
            if self.waiting.get(key) is not mine:
                raise Replaced
            del self.waiting[key]
            self.busy.add(key)
        try:
            yield
        finally:
            with self.changed:
                self.busy.discard(key)
                self.changed.notify_all()


class Finder:
    def __init__(self, store, fetch=fetch_found):
        self.store, self.fetch = store, fetch
        self.lock = threading.Lock()
        self.found = {}

    def search(self, base, kind, text):
        """Titles that fit, best first, in the shape the streaming rows use. Raises when IPTV Manager doesn't answer."""
        text = " ".join(text.split())
        if not base or len(text) < SHORTEST:
            return []
        titles = []
        for copy in self.fetch(base, kind, text, self.store.settings()["language"]):
            title, year = tidy_title(copy["title"], copy["year"])
            titles.append({
                "kind": kind, "id": copy["id"], "title": title, "year": year or "", "countries": [],
                "plot": "", "genres": [], "rating": "", "poster": copy["poster"], "backdrop": "",
                "is_4k": copy["is_4k"], "id_4k": copy["id_4k"] or "", "added": "",
            })
        self.keep(titles)
        return titles

    def keep(self, titles):
        """Remember titles from the provider, so each one can be opened, played and put on a watchlist."""
        with self.lock:
            for title in titles:
                self.found.pop((title["kind"], title["id"]), None)      # the newest go last
                self.found[title["kind"], title["id"]] = title
            for old in list(self.found)[:-KEEP]:
                del self.found[old]

    def title(self, kind, number):
        """A title that was found lately, or None."""
        with self.lock:
            return self.found.get((kind, number))
