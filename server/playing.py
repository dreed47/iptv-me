"""What each TV is playing right now, for the phone page. Kept in memory only, and gone soon after a TV stops saying so."""

import threading
import time

EXPIRE_SECONDS = 150            # a TV says it every minute
TVS = 20


class Playing:
    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.lock = threading.Lock()
        self.tvs = {}

    def says(self, tv, what):
        """What this TV plays now. Nothing when it stopped."""
        with self.lock:
            self.tvs.pop(tv, None)
            if what:
                self.tvs[tv] = (self.clock(), what)
            for old in list(self.tvs)[:-TVS]:
                del self.tvs[old]

    def now(self):
        """{tv: what} for the TVs heard from lately, always in the same order."""
        with self.lock:
            oldest = self.clock() - EXPIRE_SECONDS
            self.tvs = {tv: (at, what) for tv, (at, what) in self.tvs.items() if at > oldest}
            return {tv: what for tv, (_, what) in sorted(self.tvs.items())}
