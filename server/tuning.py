"""What a channel on Auto learned from being watched: a bigger cushion first, then another feed.

Nothing is tested in the background and nothing is saved here. The answer is worked out from the viewing that the
TV app reports, so it follows recent days, and goes back to normal two weeks after the last trouble."""

import time

from store import PRESETS

DAYS = 14                   # how long trouble counts
HALF_DAYS = 4               # viewing this much older counts half as much
MIN_STOPS = 2               # one stop can be anybody's bad luck
STOPS_PER_HOUR = 1.0
MAX_FEED = 2                # other feeds of the channel to try: the first and the second
BIGGEST = PRESETS[-1]


def steps(default, feeds=MAX_FEED):
    """What Auto tries, in order: [(preset, feed), ...]. Feed 0 is the channel's own."""
    bigger = PRESETS[PRESETS.index(default):]
    return [(p, 0) for p in bigger] + [(BIGGEST, feed) for feed in range(1, feeds + 1)]


def trouble(sessions, now):
    """Stops per hour of viewing that stopped too often, or 0. Sessions are of one channel, preset and feed."""
    day = 86400
    last = max((s["started"] + s["watched"] for s in sessions if s["stops"]), default=None)
    if last is None or now - last > DAYS * day:
        return 0
    counted = [s for s in sessions if s["started"] + s["watched"] >= last - DAYS * day]
    if sum(s["stops"] for s in counted) < MIN_STOPS:
        return 0
    stops = hours = 0
    for s in counted:
        weight = 0.5 ** (max(0, now - s["started"] - s["watched"]) / day / HALF_DAYS)
        stops += weight * s["stops"]
        hours += weight * (s["watched"] + s["stopped"]) / 3600
    rate = stops / hours if hours else float("inf")
    return rate if rate >= STOPS_PER_HOUR else 0


def choose(sessions, default, now=None, feeds=MAX_FEED):
    """(preset, feed) for a channel on Auto, from its recent sessions."""
    now = time.time() if now is None else now
    groups = {}
    for s in sessions:
        groups.setdefault((s["preset"], s["feed"]), []).append(s)
    bad = {step: rate for step, group in groups.items() if (rate := trouble(group, now))}
    ladder = steps(default, feeds)
    for preset, feed in ladder:
        # A feed that stops with a bigger cushion would stop with this one too.
        if not any((p, feed) in bad for p in PRESETS[PRESETS.index(preset):]):
            return preset, feed
    biggest = [step for step in ladder if step[0] == BIGGEST]
    return min(biggest, key=lambda step: bad.get(step, float("inf")))      # all of them stop: the best one


def learned(rows, default, now=None):
    """{(key, name): {"preset", "feed", "stops", "watched"}} for the channels that don't play the normal way."""
    channels = {}
    for r in rows:
        channels.setdefault((r["number"], r["name"]), []).append(r)
    out = {}
    for channel, sessions in channels.items():
        # IPTV Manager has other feeds only for the channels in its own list, not for one that a viewer added.
        preset, feed = choose(sessions, default, now, 0 if channel[0].startswith("feed:") else MAX_FEED)
        if (preset, feed) != (default, 0):
            out[channel] = {"preset": preset, "feed": feed, "stops": sum(s["stops"] for s in sessions),
                            "watched": sum(s["watched"] for s in sessions)}
    return out
