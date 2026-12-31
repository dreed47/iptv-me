"""Channels a person adds from everything the provider has. IPTV Manager's own list stays as it is."""

import json
import threading
import urllib.error
import urllib.parse
import urllib.request

from inside import reach
from store import FEED

ANSWER_MAX_BYTES = 2_000_000
GUIDE_MAX_BYTES = 40_000_000
GUIDE_TIMEOUT_SECONDS = 600     # the first time, IPTV Manager downloads large guides
FIND_TIMEOUT_SECONDS = 30       # the first search after a playlist refresh is slow
KEEP = 1000                     # found channels to remember, so one can be added
SHORTEST = 2


def fetch_channels(base, text, language):
    query = urllib.parse.urlencode({"q": text, "language": language})
    try:
        with urllib.request.urlopen(reach(f"{base}/api/tv/channels/find?{query}"), timeout=FIND_TIMEOUT_SECONDS) as response:
            return json.loads(response.read(ANSWER_MAX_BYTES))["channels"]
    except urllib.error.HTTPError as exc:
        if exc.code == 404:     # an IPTV Manager from before it could do this
            return []
        raise


def fetch_current(base, wanted):
    """Where these channels are now, in the same order, with None for one that is gone."""
    request = urllib.request.Request(reach(f"{base}/api/tv/channels/current"), json.dumps({"channels": wanted}).encode(),
                                     {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=FIND_TIMEOUT_SECONDS) as response:
        return json.loads(response.read(ANSWER_MAX_BYTES))["channels"]


def fetch_kept_guide(base, wanted):
    """The coming shows of these channels, in the same order."""
    request = urllib.request.Request(reach(f"{base}/api/tv/channels/guide"), json.dumps({"channels": wanted}).encode(),
                                     {"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=GUIDE_TIMEOUT_SECONDS) as response:
            return json.loads(response.read(GUIDE_MAX_BYTES))["channels"]
    except urllib.error.HTTPError as exc:
        if exc.code == 404:     # an IPTV Manager from before it could do this
            return [[] for _ in wanted]
        raise


def wanted(added):
    """How IPTV Manager wants to be asked about added channels."""
    return [{"id": key.removeprefix(FEED), "name": channel["provider_name"]} for key, channel in added.items()]


def logo_of(channel):
    """The provider's own picture of a channel. None too from an IPTV Manager that doesn't pass them on yet."""
    logo = channel.get("logo")
    return logo if isinstance(logo, str) and logo.startswith(("http://", "https://")) else None


def as_row(key, channel):
    return {"number": "", "key": key, "name": channel["title"], "tag": channel["tag"], "image": channel.get("image"),
            "path": f"/api/tv/channels/{key.removeprefix(FEED)}/stream"}


class Adding:
    def __init__(self, store, same_name, find=fetch_channels, current=fetch_current):
        self.store, self.same_name, self.find, self.current = store, same_name, find, current
        self.lock = threading.Lock()
        self.found = {}

    def in_house(self, house):
        """A test: the house list's own copy of a channel, or None. A UK channel is not the US one of the same name."""
        by_name = {}
        for r in house:
            if r["shown"]:
                by_name.setdefault(self.same_name(r["name"]), []).append(r)

        def copy_of(row):
            return next((r for r in by_name.get(self.same_name(row["name"]), ())
                         if not r.get("tag") or not row["tag"] or r["tag"] == row["tag"]), None)

        return copy_of

    def search(self, base, text, house):
        """Channels that fit, best first, without the ones in the house list. Raises when IPTV Manager doesn't answer."""
        text = " ".join(text.split())
        if not base or len(text) < SHORTEST:
            return []
        copy_of, rows = self.in_house(house), []
        for c in self.find(base, text, self.store.settings()["language"]):
            key = f"{FEED}{c['id']}"
            channel = {"provider_name": c["name"], "title": c["title"], "tag": c["tag"], "image": logo_of(c)}
            with self.lock:
                self.found.pop(key, None)                   # the newest go last
                self.found[key] = channel
                for old in list(self.found)[:-KEEP]:
                    del self.found[old]
            row = as_row(key, channel)
            if not copy_of(row):
                rows.append(row)
        return rows

    def known(self, key):
        """A found or added channel, or None."""
        with self.lock:
            found = self.found.get(key)
        return found or self.store.added_channels().get(key)

    def row(self, key):
        channel = self.known(key)
        return channel and as_row(key, channel)

    def add(self, person, key):
        channel = self.known(key)
        if not channel:
            return False
        self.store.add_channel(person, key, channel)
        return True

    def of(self, person, house):
        """The rows this person added, and all their favorites in order. A channel that is in both lists shows once,
        as the house's copy. Also says which saved keys stand behind each favorite."""
        added, copy_of = self.store.added_channels(), self.in_house(house)
        rows, behind = [], {}
        for key in self.store.favorites(person):
            if key in added:
                row = as_row(key, added[key])
                copy = copy_of(row)
                if copy:
                    behind.setdefault(copy.get("key", copy["number"]), []).append(key)
                    continue
                rows.append(row)
            behind.setdefault(key, []).append(key)
        return rows, behind

    def refresh(self, base):
        """Follow channels the provider gave another number, and their pictures. One that is gone stays saved, as it may come back."""
        added = self.store.added_channels()
        if not base or not added:
            return
        keys = list(added)
        now = self.current(base, wanted(added))
        images = {key: logo_of(c) for key, c in zip(keys, now) if c}
        changed = {key: image for key, image in images.items() if image and image != added[key]["image"]}
        if changed:
            self.store.save_channel_images(changed)
        moved = {key: f"{FEED}{c['id']}" for key, c in zip(keys, now) if c and f"{FEED}{c['id']}" != key}
        if moved:
            self.store.move_channels(moved)
