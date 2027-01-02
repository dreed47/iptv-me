"""Looks for a newer release on GitHub, so the page can say so. It never installs anything."""

import json
import logging
import os
import re
import threading
import time
import urllib.request

logger = logging.getLogger("uvicorn.error")
HERE = os.path.dirname(os.path.abspath(__file__))
FEED = "https://api.github.com/repos/dreed47/{}/releases/latest"      # never a pre-release
BETA_FEED = "https://api.github.com/repos/dreed47/{}/releases?per_page=10"
ME, MANAGER = "iptv-me", "iptv-manager"
RELEASES = "https://github.com/dreed47/iptv-me/releases"
FRESH_SECONDS = 6 * 3600
RETRY_SECONDS = 900
FIRST_TO_SAY = (0, 59)      # the first TV app that says its version
PRESS_SECONDS = 120         # GitHub answers 60 questions an hour for a whole home, and a press asks about two apps
PRESS_RETRY_SECONDS = 10
MAX_BYTES = 1_000_000
MAX_NOTES = 5000


def installed():
    with open(os.path.join(HERE, "VERSION"), encoding="utf-8") as f:
        return f.read().strip()


def numbers(version):
    """"v0.18" as (0, 18). None for anything that isn't a plain version, so it never counts as newer."""
    found = re.fullmatch(r"v?(\d{1,6}(?:\.\d{1,6}){0,3})", version.strip(), re.ASCII) if isinstance(version, str) else None
    if not found:
        return None
    parts = [int(n) for n in found[1].split(".")]
    while len(parts) > 1 and parts[-1] == 0:
        parts.pop()
    return tuple(parts)


def newest(releases):
    return max((r for r in releases if not r.get("draft") and numbers(r.get("tag_name"))), key=lambda r: numbers(r["tag_name"]))


def fetch_release(beta=False, app=ME):
    """GitHub's newest release of an app, or with beta the newest one of any kind.
    The request says nothing about this household or its version."""
    request = urllib.request.Request((BETA_FEED if beta else FEED).format(app), headers={"User-Agent": "update-check", "Accept": "application/vnd.github+json"})
    with urllib.request.urlopen(request, timeout=8) as reply:
        body = reply.read(MAX_BYTES + 1)
    if len(body) > MAX_BYTES:
        raise ValueError("release answer is too large")
    answer = json.loads(body)
    return newest(answer) if beta else answer


class Updates:
    def __init__(self, fetch=None, on=True, version=None, clock=time.monotonic, beta=False, app=ME):
        self.version = version or installed()
        self.beta = beta        # a home that tries new versions before everybody else
        self._fetch, self.on, self._clock = fetch or (lambda: fetch_release(self.beta, app)), on, clock
        self._lock = threading.Lock()
        self._next = None
        self._asked, self.answered = None, False        # when GitHub was last asked, and if that worked
        self._latest, self._notes = None, ""

    def follow(self, beta):
        """Somebody turned beta versions on or off, so what GitHub said before doesn't count anymore."""
        with self._lock:
            if beta != self.beta:
                self.beta, self._next, self._latest, self._notes = beta, None, None, ""
                self._asked, self.answered = None, False

    def check(self):
        """Somebody wants to know now. Asks GitHub, unless it answered a moment ago. Tells if GitHub answered."""
        self._refresh(pressed=True)
        return self.answered

    def compare(self, said):
        """An app that runs elsewhere: what it said about itself, and what GitHub said here when somebody pressed
        the button. That app looks only every few hours, so GitHub can know a newer version. Never asks GitHub."""
        mine = numbers(said.get("version"))
        latest = max((v for v in (said.get("latest"), self._latest) if numbers(v)), key=numbers, default=None)
        return {"version": said["version"] if mine else None, "latest": latest,
                "available": bool(numbers(latest) > mine if latest and mine else latest and said.get("available") is True)}

    def tv(self, version):
        """The app on a TV. It comes with the same release as this server. None is an app too old to say its version."""
        mine, latest = numbers(version) or (0,), numbers(self._latest)
        return {"version": version, "latest": self._latest, "available": bool(latest and latest > mine and latest >= FIRST_TO_SAY),
                "behind": mine < numbers(self.version)}

    def _refresh(self, pressed=False):
        with self._lock:
            now = self._clock()
            due = self._next
            if pressed and self._asked is not None:
                due = self._asked + (PRESS_SECONDS if self.answered else PRESS_RETRY_SECONDS)
            if not self.on or (due is not None and now < due):
                return
            self._asked, self.answered = now, False
            try:
                release = self._fetch()
                tag = release["tag_name"]
                if numbers(tag) is None:
                    raise ValueError("release has no plain version number")
                self._latest = tag.strip().removeprefix("v")
                self._notes = str(release.get("body") or "").replace("\r\n", "\n").strip()[:MAX_NOTES]
                self._next = now + FRESH_SECONDS
                self.answered = True
            except Exception as e:      # no internet, no release yet, or an answer that makes no sense
                logger.info("update check failed: %s", type(e).__name__)
                self._next = now + RETRY_SECONDS

    def state(self):
        self._refresh()
        latest, mine = numbers(self._latest), numbers(self.version)
        return {
            "version": self.version,
            "latest": self._latest,
            "available": bool(latest and mine and latest > mine),
            # The notes belong to the newest release, so they fit this copy only when it is that one or older.
            "notes": self._notes if latest and mine and latest >= mine else "",
        }
