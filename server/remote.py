"""The remote on the phone page: taps on their way to the TV app. In memory only.

The TV app asks for taps and the answer waits until there is one, so a tap arrives at once. A TV can be picked for as long as it asks.
"""

import asyncio
import threading
import time

HOLD_SECONDS = 20               # an answer without taps, so nothing in between closes the line
LOOK_SECONDS = 1                # how soon a TV that left is noticed
GAP_SECONDS = 5                 # between two questions, a TV is still there
STALE_SECONDS = 5               # an older tap would surprise whoever watches
TAPS = 20
TVS = 20


class Full(Exception):
    """More TVs than any home has."""


class Line:
    """One TV."""

    def __init__(self):
        self.name = ""
        self.ear = None         # (loop, event) of the question that waits
        self.seen = 0.0         # when the last one ended
        self.taps = []


class Remote:
    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.lock = threading.Lock()
        self.lines = {}

    def _clean(self):
        oldest = self.clock() - GAP_SECONDS
        self.lines = {tv: line for tv, line in self.lines.items() if line.ear or line.seen > oldest}

    def tvs(self):
        """{tv: name} for the TVs with the app open, always in the same order."""
        with self.lock:
            self._clean()
            return {tv: line.name for tv, line in sorted(self.lines.items())}

    def tap(self, tv, what):
        """False when that TV isn't there."""
        with self.lock:
            self._clean()
            line = self.lines.get(tv)
            if not line:
                return False
            line.taps = [*line.taps, (self.clock(), what)][-TAPS:]
            self._wake(line.ear)
            return True

    @staticmethod
    def _wake(ear):
        if ear:
            try:
                ear[0].call_soon_threadsafe(ear[1].set)
            except RuntimeError:            # that loop has ended, and the question with it
                pass

    async def listen(self, tv, name, left):
        """The next taps for this TV, or none after a while. [left] tells whether the TV hung up. A newer question ends an older one."""
        ear = (asyncio.get_running_loop(), asyncio.Event())
        with self.lock:
            self._clean()
            if tv not in self.lines and len(self.lines) >= TVS:
                raise Full
            line = self.lines.setdefault(tv, Line())
            self._wake(line.ear)
            line.ear, line.name = ear, name
        until, gone = self.clock() + HOLD_SECONDS, True
        try:
            while True:
                ear[1].clear()
                with self.lock:
                    if line.ear is not ear:
                        return []
                    now = self.clock()
                    taps, line.taps = [what for at, what in line.taps if at > now - STALE_SECONDS], []
                if taps or now >= until:
                    gone = False
                    return taps
                if await left():
                    return []
                try:
                    await asyncio.wait_for(ear[1].wait(), LOOK_SECONDS)
                except TimeoutError:
                    pass
        finally:
            with self.lock:
                if line.ear is ear:
                    line.ear = None
                    line.seen = self.clock()
                    if gone:
                        self.lines.pop(tv, None)
