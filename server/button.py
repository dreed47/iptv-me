"""Update now on the main page, for homes that installed both apps with one command.

This server can't update anything itself: it runs in a container without rights on the computer.
It makes an empty file, and the computer's own helper sees that file and installs the newest published
versions. The helper writes how that went in a file that this server can only read.
See one-install/install.sh in IPTV Manager.
"""
import http.client
import json
import os
import stat
import time
import urllib.request

from inside import reach

ANSWER_SECONDS = 60             # the helper takes over at once
LONGEST_SECONDS = 65 * 60       # the helper stops itself after an hour
MAX_MESSAGE = 500
MAX_REPLY = 1_000_000


class Button:
    def __init__(self, folder="", clock=time.time):
        self._ask = os.path.join(folder, "ask", "now") if folder else ""
        self._said = os.path.join(folder, "said", "state") if folder else ""
        self._clock = clock
        self._ignored = False

    def there(self):
        """Only when the installer could add the helper."""
        return bool(self._said) and os.path.isfile(self._said)

    def _age(self, path):
        try:
            info = os.lstat(path)
        except OSError:
            return None
        return self._clock() - info.st_mtime if stat.S_ISREG(info.st_mode) else None

    def state(self):
        """What the helper does now, and a sentence for people when an update failed."""
        waiting = self._age(self._ask)
        if waiting is not None:
            if waiting < ANSWER_SECONDS:
                return "working", ""
            self._take_back()
        if self._ignored:
            return "failed", "The computer that hosts the apps didn’t start the update."
        try:
            with open(self._said, encoding="utf-8", errors="replace") as f:
                word, _, message = f.read(MAX_MESSAGE).partition("\n")
        except OSError:
            return "ready", ""
        if word == "working" and (self._age(self._said) or 0) > LONGEST_SECONDS:
            return "failed", "The update stopped halfway."
        if word not in ("working", "done", "failed"):
            word = "ready"
        return word, message.strip() if word == "failed" else ""

    def _take_back(self):
        """So a helper that wakes up much later doesn't stop TV without anybody asking."""
        self._ignored = True
        try:
            os.remove(self._ask)
        except OSError:
            pass

    def press(self):
        with open(self._ask, "w", encoding="utf-8"):
            pass
        self._ignored = False


def ask_manager(address, path):
    """IPTV Manager's answer, or nothing when it doesn't give one."""
    if not address:
        return {}
    try:
        with urllib.request.urlopen(reach(address + path), timeout=10) as reply:
            body = reply.read(MAX_REPLY + 1)
        found = json.loads(body) if len(body) <= MAX_REPLY else {}
    except (OSError, ValueError, http.client.HTTPException):
        return {}
    return found if isinstance(found, dict) else {}
