"""What a channel on Auto learned from being watched: a bigger cushion first, then another feed. And a grade for each channel.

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
GRADE_AFTER = 30 * 60       # seconds of viewing before a channel gets a grade
MANY = 3                    # this many channels that stop, and more than half: it isn't the channels
MOST_STOP = "Most channels are stopping. Check your internet."
POOR_PER_HOUR = 5.0         # stops. Fewer than STOPS_PER_HOUR is good, and fair is between them


def weight(s, now):
    """How much a session counts: less with every day that passes."""
    return 0.5 ** (max(0, now - s["started"] - s["watched"]) / 86400 / HALF_DAYS)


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
        stops += weight(s, now) * s["stops"]
        hours += weight(s, now) * (s["watched"] + s["stopped"]) / 3600
    rate = stops / hours if hours else float("inf")
    return rate if rate >= STOPS_PER_HOUR else 0


def stopping(sessions, now):
    """{(preset, feed): stops per hour} for the ways of playing one channel that stopped too often."""
    groups = {}
    for s in sessions:
        groups.setdefault((s["preset"], s["feed"]), []).append(s)
    return {step: rate for step, group in groups.items() if (rate := trouble(group, now))}


def choose(sessions, default, now=None, feeds=MAX_FEED):
    """(preset, feed) for a channel on Auto, from its recent sessions."""
    bad = stopping(sessions, time.time() if now is None else now)
    ladder = steps(default, feeds)
    for preset, feed in ladder:
        # A feed that stops with a bigger cushion would stop with this one too.
        if not any((p, feed) in bad for p in PRESETS[PRESETS.index(preset):]):
            return preset, feed
    biggest = [step for step in ladder if step[0] == BIGGEST]
    return min(biggest, key=lambda step: bad.get(step, float("inf")))      # all of them stop: the best one


def by_channel(rows):
    channels = {}
    for r in rows:
        channels.setdefault((r["number"], r["name"]), []).append(r)
    return channels


def feeds_of(key):
    """IPTV Manager has other feeds only for the channels in its own list, not for one that a viewer added."""
    return 0 if key.startswith("feed:") else MAX_FEED


def learned(rows, default, now=None):
    """{(key, name): {"preset", "feed", "stops", "watched"}} for the channels that don't play the normal way."""
    out = {}
    for channel, sessions in by_channel(rows).items():
        preset, feed = choose(sessions, default, now, feeds_of(channel[0]))
        if (preset, feed) != (default, 0):
            out[channel] = {"preset": preset, "feed": feed, "stops": sum(s["stops"] for s in sessions),
                            "watched": sum(s["watched"] for s in sessions)}
    return out


def counted(number, thing):
    return f"{number} {thing}" + ("" if number == 1 else "s")


def reason(stops, seconds):
    """ "26 stops in 1 hour 44 minutes" """
    hours, minutes = divmod(round(seconds / 60), 60)
    parts = [counted(hours, "hour")] * bool(hours) + [counted(minutes, "minute")] * bool(minutes and hours < 10)
    return f"{counted(stops, 'stop') if stops else 'No stops'} in {' '.join(parts)}"


def grade(sessions, now):
    """(grade, reason) for one channel, or None after too little viewing. One stop can be anybody's bad luck."""
    if sum(s["watched"] for s in sessions) < GRADE_AFTER:
        return None
    stops = sum(s["stops"] for s in sessions)
    hours = sum(weight(s, now) * (s["watched"] + s["stopped"]) for s in sessions) / 3600
    rate = sum(weight(s, now) * s["stops"] for s in sessions) / hours
    level = "good" if stops < MIN_STOPS or rate < STOPS_PER_HOUR else "fair" if rate <= POOR_PER_HOUR else "poor"
    return level, reason(stops, sum(s["watched"] for s in sessions))


def grades(rows, presets, default, now=None):
    """{(key, name): {"level", "reason", "tip"}} for the channels watched long enough lately.

    [presets] are the picture modes that somebody chose, by key. A channel that plays another way now gets the grade of
    that way, once there is enough viewing of it."""
    now = time.time() if now is None else now
    out = {}
    for channel, sessions in by_channel(rows).items():
        key, antenna = channel[0], channel[0].startswith("ant:")
        recent = [s for s in sessions if s["started"] + s["watched"] > now - DAYS * 86400]
        way = (presets[key], 0) if presets.get(key) else choose(sessions, default, now, feeds_of(key))
        played = None if antenna else grade([s for s in recent if (s["preset"], s["feed"]) == way], now)
        found = played or grade(recent, now)
        if not found:
            continue
        level, why = found
        tip = None
        if level == "poor":
            bad = stopping(sessions, now)
            if antenna:
                tip = "Check the antenna."
            elif all((BIGGEST, feed) in bad for feed in range(feeds_of(key) + 1)):
                tip = "This channel's feed is bad. More buffering won't fix it."
            elif presets.get(key) and feeds_of(key):
                tip = "Try Auto. It can try other feeds."
        out[channel] = {"level": level, "reason": why, "tip": tip}
    iptv = [g for (key, _), g in out.items() if not key.startswith("ant:")]
    stops = [g for g in iptv if g["level"] != "good"]
    if len(stops) >= MANY and len(stops) > len(iptv) / 2:
        for g in stops:
            g["tip"] = MOST_STOP
    return out
