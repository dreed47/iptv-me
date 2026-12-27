"""TV listings for the app: what is on each channel now and for the next day or two."""

import logging
import threading
import time
import xml.etree.ElementTree as ElementTree
from datetime import datetime

logger = logging.getLogger("uvicorn.error")
KEEP_SECONDS = 48 * 3600            # an outage this long still leaves something to show
RETRY_SECONDS = 600
FIRST_WAIT_SECONDS = 30             # with nothing saved yet, wait this long for the first listings
ABOUT_CHARACTERS = 300


def parse_guide(xml, now):
    """XMLTV listings by channel number: {"8.1": [{"start", "end", "title", "episode", "about"}, ...]}, in order."""
    root = ElementTree.fromstring(xml)
    numbers, names = {}, {}
    for channel in root.iter("channel"):
        found = numbers.setdefault(channel.get("id"), set())
        found.update(e.text for e in channel.findall("lcn") if e.text)
        names.setdefault(channel.get("id"), set()).update(e.text for e in channel.findall("display-name"))
    shows = {}
    for p in root.iter("programme"):
        title, start, end = text(p, "title"), moment(p.get("start")), moment(p.get("stop"))
        # A channel without listings repeats its own name all day. That says nothing about what is on.
        if not title or title in names.get(p.get("channel"), ()) or start is None or end is None:
            continue
        if end > now and start < now + KEEP_SECONDS:
            shows.setdefault(p.get("channel"), []).append(
                {"start": start, "end": end, "title": title, "episode": text(p, "sub-title"), "about": shorten(text(p, "desc"))})
    return {number: in_order(rows) for channel, rows in shows.items() for number in numbers.get(channel, ())}


def text(programme, tag):
    return " ".join((programme.findtext(tag) or "").split())


def shorten(about):
    return about if len(about) <= ABOUT_CHARACTERS else about[:ABOUT_CHARACTERS].rsplit(" ", 1)[0] + "\u2026"


def moment(stamp):
    """"20261227180000 +0000" as seconds since 1970. No time zone means UTC."""
    try:
        when = (stamp or "").split()
        return int(datetime.strptime(f"{when[0]} {when[1] if len(when) > 1 else '+0000'}", "%Y%m%d%H%M%S %z").timestamp())
    except (ValueError, IndexError):
        return None


def in_order(rows):
    """By start time, one at a time: a show that starts before the last one ends loses its beginning."""
    out, last = [], 0
    for r in sorted(rows, key=lambda r: (r["start"], r["end"])):
        start = max(r["start"], last)
        if r["end"] > start:
            out.append({**r, "start": start})
            last = r["end"]
    return out


class Guide:
    """Listings from one source. Old ones are served while new ones load, and survive a restart or an outage."""

    def __init__(self, store, kind, fetch, fresh_seconds):
        self.store, self.cache, self.fetch, self.fresh = store, "guide." + kind, fetch, fresh_seconds
        self.lock = threading.Lock()
        self.saved = store.cache_get(self.cache) or {}
        self.worker, self.tried = None, None

    def shows(self, base, wait=True):
        """{"8.1": [show, ...]} for the source at this address. Without "wait", nothing until the first listings are in."""
        if not base:
            return {}
        with self.lock:
            due = self.saved.get("base") != base or not 0 <= time.time() - self.saved["at"] < self.fresh
            waited = self.tried is None or self.tried[0] != base or time.monotonic() - self.tried[1] > RETRY_SECONDS
            if due and waited and not (self.worker and self.worker.is_alive()):
                self.tried = base, time.monotonic()
                self.worker = threading.Thread(target=self.load, args=(base,), daemon=True)
                self.worker.start()
            worker = self.worker
        if wait and worker and self.saved.get("base") != base:
            worker.join(FIRST_WAIT_SECONDS)
        saved = self.saved
        return saved["shows"] if saved.get("base") == base else {}

    def load(self, base):
        try:
            shows = parse_guide(self.fetch(base), time.time())
            if not shows:
                raise ValueError("no listings")
            saved = {"base": base, "at": time.time(), "shows": shows}
            self.store.cache_put(self.cache, saved)
            self.saved = saved
        except Exception as exc:
            logger.warning("Listings (%s) failed: %s", self.cache, type(exc).__name__)   # the full error can hold a key
