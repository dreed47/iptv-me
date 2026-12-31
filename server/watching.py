"""Plays an episode, a movie or a news channel in a tablet's browser, for the Watch page.

ffmpeg repacks the video into the short pieces that Safari asks for, and turns the sound into stereo AAC when it is
anything else. Only the picture of an antenna channel is converted: it is in MPEG-2, which a browser can't show, and
often interlaced. It becomes H.264 of at most 720 lines and 30 pictures a second, which takes about one processor core.

One device plays at a time. IPTV Manager sees everything from this server as one screen, so a second device would take
the first one's stream.
"""

import asyncio
import json
import logging
import re
import shutil
import struct
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException
from fastapi.middleware.gzip import GZipMiddleware
from fastapi.responses import FileResponse, Response

from inside import reach

logger = logging.getLogger("uvicorn.error")
PIECE = 6.0             # seconds, about: a piece can only start at a keyframe
AHEAD = 4               # wait instead of jumping when the wanted piece is this close
KEEP_BEHIND = 40        # pieces kept for a skip back
IDLE_SECONDS = 40       # without a request before the provider's stream is let go
FORGET_SECONDS = 1800   # and before the pieces go too
WAIT_SECONDS = 40
LONGEST_PIECE = 12      # seconds, what Safari hears about a channel in HEVC
HEAD_START = 40         # seconds of such a channel that must be ready before it starts
SLOWEST_START = 45      # seconds after which it starts with less
OFFSET = 10             # added to all times: the first frames of a file can come before 0, which a piece can't say
SUBTITLE_LAG = 0.5      # a piece's last words can arrive just after its picture
INDEX_MAX_BYTES = 30_000_000
KNOWN_MAX = 200
BUSY = "All streams are in use. Try again when a TV is done."
ELSEWHERE = "Another device is watching on this page. Try again when it is done."
TAKEN = "Another device is watching now."
CANT_PLAY = "This episode doesn’t play in a browser. Watch it on the TV."
NO_TUNER = "All antenna tuners are in use. Try again when a TV or a recording is done."
NO_CHANNEL = "This channel isn’t playing right now."
NO_EPISODE = "This episode isn’t playing right now."
TEXT_SUBTITLES = {"subrip", "ass", "ssa", "mov_text", "webvtt", "text"}

# Interlaced pictures are made whole, and pixels square. A small picture stays small.
FROM_ANTENNA = (
    "-vf", "fps=30000/1001,yadif=0:-1:1,scale=w='trunc(min(720,ih)*dar/2)*2':h='min(720,ih)':flags=fast_bilinear,setsar=1",
    "-c:v", "libx264", "-preset", "superfast", "-crf", "22", "-maxrate", "5M", "-bufsize", "10M", "-pix_fmt", "yuv420p",
    "-force_key_frames", "expr:gte(t,n_forced*2)")

# What files call each language: the codes, then the names. The names match LANGUAGE_NAMES in Movies.kt.
LANGUAGES = {
    "en": (("en", "eng"), ("english",)),
    "es": (("es", "spa"), ("spanish", "español", "castellano")),
    "fr": (("fr", "fre", "fra"), ("french", "français")),
    "de": (("de", "ger", "deu"), ("german", "deutsch")),
    "it": (("it", "ita"), ("italian",)),
    "pt": (("pt", "por"), ("portuguese", "português")),
    "nl": (("nl", "dut", "nld"), ("dutch", "nederlands")),
    "pl": (("pl", "pol"), ("polish", "polski")),
    "tr": (("tr", "tur"), ("turkish", "türkçe")),
}


class CantWatch(Exception):
    """Has a message for the person who is watching."""


# ---- Where the pieces of a file can start ------------------------------------------------------

def read_part(url, start, size):
    request = urllib.request.Request(reach(url), headers={"Range": f"bytes={start}-{start + size - 1}"})
    with urllib.request.urlopen(request, timeout=30) as reply:
        if reply.status != 206:
            raise ValueError("no range support")
        return reply.read(size)


def keyframes(url):
    """(keyframe times, length in seconds, whether it is an MP4), from the file's own index."""
    head = read_part(url, 0, 1 << 18)
    if head[:4] == b"\x1a\x45\xdf\xa3":
        return (*matroska(url, head), False)
    if head[4:8] in (b"ftyp", b"moov", b"free", b"skip", b"wide", b"mdat"):
        return (*mp4(url, head), True)
    raise ValueError("neither Matroska nor MP4")


def _number(data, at, keep_marker):
    length = 9 - data[at].bit_length()
    if length > 8:
        raise ValueError("bad EBML number")
    value = int.from_bytes(data[at:at + length])
    return (value if keep_marker else value & ((1 << 7 * length) - 1)), at + length


def _elements(data, at=0, end=None):
    end = len(data) if end is None else min(end, len(data))
    while at < end - 1:
        try:
            kind, at = _number(data, at, True)
            size, at = _number(data, at, False)
        except (IndexError, ValueError):
            return
        yield kind, at, size
        at += size


def _children(data):
    return {kind: data[at:at + size] for kind, at, size in _elements(data)}


def matroska(url, head):
    segment = next((at for kind, at, _ in _elements(head) if kind == 0x18538067), None)
    if segment is None:
        raise ValueError("no segment")
    cues_at, scale, length, video = None, 1_000_000, 0.0, None
    for kind, at, size in _elements(head, segment):
        part = head[at:at + size]
        if kind == 0x114D9B74:                              # SeekHead
            for _, a, s in _elements(part):
                found = _children(part[a:a + s])
                if found.get(0x53AB) == b"\x1c\x53\xbb\x6b":
                    cues_at = segment + int.from_bytes(found.get(0x53AC, b""))
        elif kind == 0x1549A966:                            # Info
            found = _children(part)
            scale = int.from_bytes(found[0x2AD7B1]) if 0x2AD7B1 in found else scale
            if 0x4489 in found:
                length = struct.unpack(">f" if len(found[0x4489]) == 4 else ">d", found[0x4489])[0]
        elif kind == 0x1654AE6B:                            # Tracks
            for _, a, s in _elements(part):
                track = _children(part[a:a + s])
                if video is None and track.get(0x83) == b"\x01":
                    video = int.from_bytes(track.get(0xD7, b""))
        elif kind == 0x1F43B675:                            # Cluster: the video starts here
            break
    if cues_at is None:
        raise ValueError("no index")
    data = read_part(url, cues_at, 1 << 16)
    kind, at = _number(data, 0, True)
    size, at = _number(data, at, False)
    if kind != 0x1C53BB6B or size > INDEX_MAX_BYTES:
        raise ValueError("no index where the file says")
    if at + size > len(data):
        data += read_part(url, cues_at + len(data), at + size - len(data))
    times = set()
    for _, a, s in _elements(data, at, at + size):
        point, when, tracks = data[a:a + s], None, set()
        for k, x, n in _elements(point):
            if k == 0xB3:
                when = int.from_bytes(point[x:x + n])
            elif k == 0xB7:
                tracks.add(int.from_bytes(_children(point[x:x + n]).get(0xF7, b"")))
        if when is not None and video in tracks:
            times.add(when * scale / 1e9)
    return sorted(times), length * scale / 1e9


def _boxes(data, at=0):
    while at + 8 <= len(data):
        size, kind = struct.unpack_from(">I4s", data, at)
        skip = 8
        if size == 1 and at + 16 <= len(data):
            size, skip = struct.unpack_from(">Q", data, at + 8)[0], 16
        elif size == 0:
            size = len(data) - at
        if size < skip:
            return
        yield kind, data[at + skip:at + size]
        at += size


def _runs(table, signed=False):
    """(count, value) pairs of a time table."""
    count = struct.unpack_from(">I", table, 4)[0]
    return struct.iter_unpack(">Ii" if signed else ">II", table[8:8 + 8 * count])


def mp4(url, head):
    moov = _find_moov(url, head)
    if any(kind == b"mvex" for kind, _ in _boxes(moov)):
        raise ValueError("a fragmented MP4 has no index")
    movie_scale = 0
    for kind, trak in _boxes(moov):
        if kind == b"mvhd":
            movie_scale = struct.unpack_from(">I", trak, 20 if trak[0] else 12)[0]
        if kind != b"trak":
            continue
        track = dict(_boxes(trak))
        media = dict(_boxes(track.get(b"mdia", b"")))
        if media.get(b"hdlr", b"")[8:12] != b"vide":
            continue
        tables = dict(_boxes(dict(_boxes(media[b"minf"]))[b"stbl"]))
        times, total, scale = _mp4_times(media[b"mdhd"], tables)
        shift = _mp4_shift(track, movie_scale, scale)
        return sorted({max(0.0, t / scale + shift) for t in times}), total / scale
    raise ValueError("no video")


def _find_moov(url, head):
    at, part = 0, head
    for _ in range(20):
        if len(part) < 16:
            break
        size, kind = struct.unpack_from(">I4s", part)
        if size == 1:
            size = struct.unpack_from(">Q", part, 8)[0]
        if kind == b"moov":
            if size > INDEX_MAX_BYTES:
                break
            box = part[:size] if size <= len(part) else part + read_part(url, at + len(part), size - len(part))
            return next(_boxes(box))[1]
        if size < 8:
            break
        at += size
        part = head[at:] if at + 16 <= len(head) else read_part(url, at, 1 << 16)
    raise ValueError("no index")


def _mp4_times(mdhd, tables):
    """The keyframes' times and the length, in the track's own units."""
    scale = struct.unpack_from(">I", mdhd, 20 if mdhd[0] else 12)[0]
    keys = None                                             # without this table, every frame is a keyframe
    if b"stss" in tables:
        count = struct.unpack_from(">I", tables[b"stss"], 4)[0]
        keys = set(struct.unpack_from(f">{count}I", tables[b"stss"], 8))
    late = _runs(tables[b"ctts"], signed=True) if b"ctts" in tables else iter(())
    left, by = 0, 0
    times, now, number = [], 0, 0
    for count, step in _runs(tables[b"stts"]):
        for _ in range(count):
            number += 1
            if not left:
                left, by = next(late, (1 << 40, 0))
            left -= 1
            if keys is None or number in keys:
                times.append(now + by)
            now += step
    return times, now, scale


def _mp4_shift(track, movie_scale, scale):
    """Seconds to add, from the edit list: the first frame seldom has time 0 in the track itself."""
    edits = dict(_boxes(track.get(b"edts", b""))).get(b"elst")
    if not edits:
        return 0.0
    form, wide = (">Qq", 20) if edits[0] else (">Ii", 12)
    shift = 0.0
    for n in range(struct.unpack_from(">I", edits, 4)[0]):
        lasts, media_time = struct.unpack_from(form, edits, 8 + n * wide)
        if media_time >= 0:
            return shift - media_time / scale
        shift += lasts / (movie_scale or 1)
    return shift


def group(times):
    """Which keyframes start a piece."""
    starts = [0.0]
    for t in times:
        if t - starts[-1] >= PIECE - 0.5:
            starts.append(t)
    return starts


# ---- Which sound and which subtitles ------------------------------------------------------------

def _tags(stream):
    tags = {k.lower(): str(v) for k, v in (stream.get("tags") or {}).items()}
    return tags.get("language", "").lower(), tags.get("title", "").lower()


def _speaks(stream, language):
    code, label = _tags(stream)
    codes, names = LANGUAGES.get(language, ((language,), ()))
    if code and code != "und":
        return code.split("-")[0] in codes
    return any(name in label for name in names)


def pick_sound(streams, language):
    """The first sound in the language that isn't commentary, else the first one."""
    sounds = [s for s in streams if s.get("codec_type") == "audio"]
    plain = [s for s in sounds if "commentary" not in _tags(s)[1]] or sounds
    return next((s for s in plain if _speaks(s, language)), plain[0] if plain else None)


def pick_subtitles(streams, language):
    """As subtitlesIn in Movies.kt: full ones first, then ones that describe sounds, then ones for foreign speech."""
    def rank(stream):
        label, flags = _tags(stream)[1], stream.get("disposition") or {}
        if flags.get("forced") or any(word in label for word in ("forced", "signs", "foreign")):
            return 3
        if "commentary" in label:
            return 2
        return 1 if flags.get("hearing_impaired") or any(word in label for word in ("sdh", "cc", "hearing")) else 0

    fit = [s for s in streams if s.get("codec_type") == "subtitle" and s.get("codec_name") in TEXT_SUBTITLES
           and _speaks(s, language)]
    return min(fit, key=rank, default=None)


def describe(streams, times, length, is_mp4, language):
    """All that playing an episode needs to know. Raises ValueError for one that a browser can't play."""
    video = next((s for s in streams if s.get("codec_type") == "video"
                  and not (s.get("disposition") or {}).get("attached_pic")), None)
    if not video or not times or length <= 0:
        raise ValueError("no video")
    codec, pixels = video.get("codec_name"), video.get("pix_fmt") or ""
    if codec not in ("h264", "hevc") or (codec == "h264" and pixels not in ("yuv420p", "yuvj420p", "")):
        raise ValueError(f"video is {codec} {pixels}")
    sound, words = pick_sound(streams, language), pick_subtitles(streams, language)
    return {
        "starts": group(times), "length": length, "mp4": is_mp4, "hevc": codec == "hevc", "video": video["index"],
        "sound": sound and sound["index"], "aac": bool(sound) and sound.get("codec_name") == "aac",
        "words": words and words["index"],
    }


async def probe(url):
    """The streams in a file, from ffprobe."""
    process = await asyncio.create_subprocess_exec(
        "ffprobe", "-v", "error", "-show_streams", "-of", "json", reach(url),
        stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
    try:
        out, _ = await asyncio.wait_for(process.communicate(), WAIT_SECONDS)
    except asyncio.TimeoutError:
        process.kill()
        await process.wait()
        raise ValueError("ffprobe took too long")
    return json.loads(out or b"{}").get("streams") or []


# ---- Playlists and subtitles --------------------------------------------------------------------

def _lengths(info):
    ends = info["starts"][1:] + [info["length"]]
    return [max(0.001, end - start) for start, end in zip(info["starts"], ends)]


def _start_line(start):
    return [f"#EXT-X-START:TIME-OFFSET={start:.3f},PRECISE=YES"] if start > 0 else []


def master(info, start, language, name):
    lines = ["#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-INDEPENDENT-SEGMENTS", *_start_line(start)]
    group_name = ""
    if info["words"] is not None:
        lines.append(f'#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="words",NAME="{name}",LANGUAGE="{language}",'
                     'DEFAULT=YES,AUTOSELECT=YES,FORCED=NO,URI="words.m3u8"')
        group_name = ',SUBTITLES="words"'
    return "\n".join([*lines, f"#EXT-X-STREAM-INF:BANDWIDTH=8000000{group_name}", f"video.m3u8?start={start:.3f}", ""])


def playlist(info, start=0.0, words=False):
    lengths = _lengths(info)
    end = "vtt" if words else "m4s" if info["hevc"] else "ts"
    lines = ["#EXTM3U", "#EXT-X-VERSION:7", f"#EXT-X-TARGETDURATION:{int(max(lengths) + 0.999)}",
             "#EXT-X-MEDIA-SEQUENCE:0", "#EXT-X-PLAYLIST-TYPE:VOD"]
    if not words:
        lines += ["#EXT-X-INDEPENDENT-SEGMENTS", *_start_line(start)]
        if info["hevc"]:
            lines.append('#EXT-X-MAP:URI="init.mp4"')
    for number, length in enumerate(lengths):
        lines += [f"#EXTINF:{length:.3f},", f"{number}.{end}"]
    return "\n".join([*lines, "#EXT-X-ENDLIST", ""])


_CUE = re.compile(r"^((?:\d+:)?\d+:\d+\.\d+) --> ((?:\d+:)?\d+:\d+\.\d+)([^\n]*)\n(.*?)(?:\n\n|\Z)", re.M | re.S)


def _seconds(text):
    total = 0.0
    for part in text.split(":"):
        total = total * 60 + float(part)
    return total


def read_cues(text):
    """{(start, end, words)} of a WebVTT file. The last line may still be half written."""
    whole = text[:text.rfind("\n") + 1]
    return {(_seconds(a), _seconds(b), words.strip()) for a, b, _, words in _CUE.findall(whole) if words.strip()}


def _clock(seconds):
    whole = round(seconds * 1000)
    return f"{whole // 3_600_000:02}:{whole // 60_000 % 60:02}:{whole // 1000 % 60:02}.{whole % 1000:03}"


def write_cues(cues, start, end):
    """The part of the subtitles that shows during one piece."""
    out = ["WEBVTT", f"X-TIMESTAMP-MAP=MPEGTS:{OFFSET * 90000},LOCAL:00:00:00.000", ""]
    for a, b, words in sorted(cues):
        if a < end and b > start:
            out += [f"{_clock(a)} --> {_clock(b)}", words, ""]
    return "\n".join([*out, ""])


def split_mp4(data):
    """(the part that describes the video, the video) of a small fragmented MP4."""
    at, cut = 0, None
    while at + 8 <= len(data):
        size, kind = struct.unpack_from(">I4s", data, at)
        if kind in (b"moof", b"styp", b"sidx") and cut is None:
            cut = at
        if size < 8:
            break
        if kind == b"mfra":
            data = data[:at]
            break
        at += size
    if cut is None:
        raise ValueError("no video in this piece")
    return data[:cut], data[cut:]


def is_hevc(data):
    """Whether the video in an MPEG transport stream is HEVC, from the table that lists its streams."""
    table = None
    for at in range(0, len(data) - 187, 188):
        packet = data[at:at + 188]
        if packet[0] != 0x47:
            return False
        pid, begins = (packet[1] & 0x1F) << 8 | packet[2], packet[1] & 0x40
        if not begins or pid not in (0, table):
            continue
        body = packet[5 + packet[4] if packet[3] & 0x20 else 4:]
        section = body[1 + body[0]:] if body else b""
        if len(section) < 12:
            continue
        end = min(3 + ((section[1] & 0x0F) << 8 | section[2]) - 4, len(section) - 4)
        if pid == 0:
            table = (section[10] & 0x1F) << 8 | section[11]
            continue
        entry = 12 + ((section[10] & 0x0F) << 8 | section[11])
        while entry < end:
            if section[entry] == 0x24:
                return True
            entry += 5 + ((section[entry + 3] & 0x0F) << 8 | section[entry + 4])
        return False
    return False


def small_pieces(text):
    """A channel's playlist, with the small MP4 pieces that Safari needs for HEVC.

    These channels often have pieces of 1 to 10 seconds. Safari starts three times the longest piece behind
    the newest one, so a length that is too short, or that grows later, makes it run out of video.
    """
    text = re.sub(r"(?<=#EXT-X-TARGETDURATION:)\d+", lambda found: str(max(int(found[0]), LONGEST_PIECE)), text)
    text = re.sub(r"^n(\d+)\.ts$", r"n\1.m4s", text, flags=re.M)
    text = re.sub(r"^#EXT-X-VERSION:\d+$", "#EXT-X-VERSION:7", text, flags=re.M)
    return text.replace("#EXTINF", '#EXT-X-MAP:URI="init.mp4"\n#EXTINF', 1)


async def repack(path, sound=True):
    """(description, video) of a piece of HEVC, which Safari takes only in an MP4."""
    process = await asyncio.create_subprocess_exec(
        "ffmpeg", "-nostdin", "-v", "error", "-copyts", "-i", str(path), "-map", "0", "-c", "copy", "-tag:v", "hvc1",
        *(["-bsf:a", "aac_adtstoasc"] if sound else []), "-avoid_negative_ts", "disabled",
        "-use_editlist", "0", "-f", "mp4",
        "-movflags", "delay_moov+default_base_moof+frag_discont+frag_keyframe", "pipe:1",
        stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
    out, _ = await process.communicate()
    return split_mp4(out)


# ---- The one stream this page has open -----------------------------------------------------------

def read_room(base):
    """Whether IPTV Manager has a stream free."""
    with urllib.request.urlopen(reach(f"{base}/api/active_streams"), timeout=10) as reply:
        state = json.loads(reply.read(2_000_000))
    return len(state["streams"]) < (state.get("max_sessions") or 1)


class Player:
    def __init__(self, room=read_room, index=keyframes, streams=probe):
        self._room, self._index, self._streams = room, index, streams
        self.lock = asyncio.Lock()
        self.base = ""
        self.device = None
        self.what = None                    # ("episode", series, episode) or ("channel", key)
        self.url = ""
        self.info = None
        self.known = {}                     # {(url, language): info}
        self.seen = 0.0
        self.messages = {}                  # the last one for each device
        self.work = None
        self.folder = None
        self.process = None
        self.runs = self.first = self.failures = 0
        self.last = None                    # the piece wanted last
        self.done = {}                      # {piece: (file, when it was noticed)}
        self.cues = set()
        self.head = None                    # what a browser needs before the first HEVC piece
        self.live_hevc = None               # whether the channel is in HEVC, known from its first piece
        self.watcher = None

    def running(self):
        return self.process is not None and self.process.returncode is None

    def message(self, device):
        return self.messages.get(device, "")

    def _says(self, message):
        """The error to raise. A video element can't show a reply's text, so the page asks for the message."""
        self.messages[self.device] = message
        while len(self.messages) > 20:
            self.messages.pop(next(iter(self.messages)))
        return CantWatch(message)

    # Starting and stopping

    async def _take(self, device, what, base):
        """Give the player to this device, for this title. The caller holds the lock."""
        if self.device not in (None, device) and (self.running() and time.monotonic() - self.seen < IDLE_SECONDS):
            self.messages[device] = ELSEWHERE
            raise CantWatch(ELSEWHERE)
        if self.device not in (None, device):
            self._says(TAKEN)           # to the device that paused for a long time
        if (self.device, self.what) != (device, what):
            await self.clear()
        self.device, self.what, self.base, self.seen, self.failures = device, what, base, time.monotonic(), 0
        self.messages.pop(device, None)
        if self.watcher is None or self.watcher.done():
            self.watcher = asyncio.create_task(self._watch())

    async def _stop(self):
        self._collect()
        process, self.process = self.process, None
        if process and process.returncode is None:
            process.terminate()
            try:
                await asyncio.wait_for(process.wait(), 5)
            except asyncio.TimeoutError:
                process.kill()
                await process.wait()

    async def clear(self):
        await self._stop()
        self.device = self.what = self.info = self.folder = self.head = self.last = None
        self.done, self.cues = {}, set()
        if self.work:
            shutil.rmtree(self.work, ignore_errors=True)
            self.work = None

    async def stop(self, device):
        """This device is done."""
        async with self.lock:
            if self.device == device:
                await self.clear()

    async def close(self):
        if self.watcher:
            self.watcher.cancel()
        async with self.lock:
            await self.clear()

    async def _watch(self):
        while True:
            await asyncio.sleep(5)
            async with self.lock:
                quiet = time.monotonic() - self.seen
                if self.what and quiet > FORGET_SECONDS:
                    await self.clear()
                elif self.running() and quiet > IDLE_SECONDS:
                    logger.info("Watch page: nobody is watching, so the stream is stopped")
                    if self.what[0] == "channel":
                        await self.clear()
                    else:
                        await self._stop()

    async def _free(self):
        """Wait for a free stream. The one this page just had takes a moment to be let go."""
        for _ in range(10):
            try:
                if await asyncio.to_thread(self._room, self.base):
                    return
            except (OSError, ValueError, KeyError, TypeError) as exc:
                logger.warning("Watch page: IPTV Manager didn't answer: %s", type(exc).__name__)
                raise self._says("IPTV Manager isn’t answering.")
            await asyncio.sleep(0.5)
        raise self._says(BUSY)

    async def _run(self, arguments, antenna=False):
        """Start ffmpeg. The caller holds the lock and has stopped the last one."""
        if not antenna:                     # an antenna channel takes none of the provider's streams
            await self._free()
        if self.work is None:
            self.work = Path(tempfile.mkdtemp(prefix="iptv-me-watch-"))
        self.runs += 1
        self.folder = self.work / str(self.runs)
        self.folder.mkdir()
        with open(self.folder / "errors.txt", "wb") as errors:
            self.process = await asyncio.create_subprocess_exec(
                "ffmpeg", "-nostdin", "-v", "error", *arguments, cwd=self.folder,
                stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.DEVNULL, stderr=errors)

    # Episodes

    async def episode(self, device, what, base, url, language, start=0.0):
        """What the playlists need. Starts the video as well, at the place the browser is about to ask for."""
        async with self.lock:
            await self._take(device, what, base)
            self.url = url
            if self.info is None:
                self.info = await self._describe(url, language)
            number = self._piece_at(start)
            if number not in self.done and not self._near(number):
                await self._start(number)
            return self.info

    def current(self, device, what):
        return self.info if (self.device, self.what) == (device, what) else None

    def _stopped(self):
        return "This movie isn’t playing right now." if self.what and self.what[0] == "movie" else NO_EPISODE

    def _refused(self):
        return "This movie doesn’t play in a browser. Watch it on the TV." if self.what and self.what[0] == "movie" else CANT_PLAY

    async def _describe(self, url, language):
        if (url, language) in self.known:
            return self.known[url, language]
        await self._free()
        began = time.monotonic()
        try:
            times, length, is_mp4 = await asyncio.to_thread(self._index, url)
            info = describe(await self._streams(url), times, length, is_mp4, language)
        except urllib.error.HTTPError as exc:
            logger.warning("Watch page: IPTV Manager answered %d", exc.code)
            raise self._says(BUSY if exc.code == 429 else self._stopped())
        except OSError as exc:
            logger.warning("Watch page: can't read the %s: %s", self.what[0], type(exc).__name__)
            raise self._says(self._stopped())
        except (ValueError, KeyError, IndexError, struct.error) as exc:
            logger.warning("Watch page: can't play this %s: %s", self.what[0], exc)
            raise self._says(self._refused())
        logger.info("Watch page: read the index in %.1f s, %d pieces", time.monotonic() - began, len(info["starts"]))
        while len(self.known) >= KNOWN_MAX:
            self.known.pop(next(iter(self.known)))
        self.known[url, language] = info
        return info

    def _piece_at(self, seconds):
        starts = self.info["starts"]
        return max((n for n, start in enumerate(starts) if start <= seconds + 0.001), default=0)

    def _collect(self):
        """Note the finished pieces: one is finished when the next one exists or ffmpeg ended well."""
        if self.what is None or self.what[0] == "channel" or self.folder is None:
            return
        made = sorted(int(path.stem) for path in self.folder.glob("*.ts"))
        if made and not (self.process and self.process.returncode == 0):
            made.pop()
        now = time.monotonic()
        for number in made:
            if self.done.get(number, (None,))[0] != self.folder / f"{number}.ts":
                self.done[number] = (self.folder / f"{number}.ts", now)
        if self.last is not None:
            for number in [n for n in self.done if n < self.last - KEEP_BEHIND]:
                self.done.pop(number)[0].unlink(missing_ok=True)

    def _near(self, number):
        """Whether the ffmpeg that runs now makes this piece soon."""
        latest = max((n for n, (path, _) in self.done.items() if path.parent == self.folder), default=self.first - 1)
        return self.running() and self.first <= number <= latest + 1 + AHEAD

    async def _start(self, number):
        await self._stop()
        info, start = self.info, self.info["starts"][number]
        logger.info("Watch page: %s from %d s", self.what[0], start)
        self.first = self.last = number
        sound = ["-an"] if info["sound"] is None else [
            "-map", f"0:{info['sound']}", *(["-c:a", "copy"] if info["aac"] else ["-c:a", "aac", "-b:a", "192k", "-ac", "2"])]
        # Counted from the first frame of this run, and a touch early so that rounding can't skip one.
        cuts = [f"{t - start - 0.05:.3f}" for t in info["starts"][number + 1:]]
        # ffmpeg looks 3/23 s early in a Matroska file when the video has B-frames, so aim that much later.
        seek = ["-ss", f"{start + (0.01 if info['mp4'] else 0.14):.3f}"] if number else []
        words = [] if info["words"] is None else [
            "-map", f"0:{info['words']}", "-c:s", "webvtt", "-f", "webvtt", "-flush_packets", "1", "words.vtt"]
        await self._run([
            "-readrate", "1.2", "-readrate_initial_burst", "60", *seek, "-copyts", "-i", reach(self.url),
            "-map", f"0:{info['video']}", *sound, "-c:v", "copy", "-output_ts_offset", str(OFFSET),
            "-f", "segment", "-segment_format", "mpegts", "-segment_format_options", "mpegts_copyts=1",
            "-segment_times", ",".join(cuts) or "999999", "-segment_start_number", str(number), "%d.ts", *words])

    async def piece(self, device, what, number):
        """The file with this piece of the episode, or None when the episode ends before it."""
        deadline = time.monotonic() + WAIT_SECONDS
        while time.monotonic() < deadline:
            async with self.lock:
                if self.current(device, what) is None:
                    return None
                self.seen = time.monotonic()
                self._collect()
                if number in self.done:
                    self.last = number
                    return self.done[number][0]
                ended = self.process.returncode if self.process else None
                if ended == 0 and number >= self.first and self.process:
                    return None
                if not self._near(number):
                    if ended:
                        self.failures += 1
                        logger.warning("Watch page: ffmpeg ended with %d", ended)
                        if self.failures > 3:
                            raise self._says(self._stopped())
                        await asyncio.sleep(1)
                    await self._start(number)
            await asyncio.sleep(0.15)
        raise self._says("The provider is too slow right now. Try again.")

    async def small_mp4(self, device, what, number):
        """(description, video) of a piece of an episode in HEVC."""
        path = await self.piece(device, what, number)
        info = self.current(device, what)
        if path is None or info is None:
            return None
        try:
            head, video = await repack(path, info["sound"] is not None)
        except ValueError:
            raise self._says(self._refused())
        if self.current(device, what) is info:
            self.head = self.head or head
        return head, video

    async def opening(self, device, what):
        """What a browser reads before the first piece of HEVC. All pieces share it."""
        if self.current(device, what) and self.head is None:
            made = await self.small_mp4(device, what, self.last or 0)
            return made and made[0]
        return self.head if self.current(device, what) else None

    async def words(self, device, what, number):
        """The subtitles during this piece. Asking for them never moves the video."""
        deadline = time.monotonic() + WAIT_SECONDS
        while time.monotonic() < deadline:
            info = self.current(device, what)
            if info is None:
                return None
            async with self.lock:
                self._collect()
                ready = number in self.done and time.monotonic() - self.done[number][1] >= SUBTITLE_LAG
                file = self.folder and self.folder / "words.vtt"
                if file and file.exists():
                    self.cues |= read_cues(file.read_text("utf-8", "replace"))
                over = self.process is not None and self.process.returncode == 0
            if ready or over:
                start = info["starts"][number]
                return write_cues(self.cues, start, start + _lengths(info)[number])
            await asyncio.sleep(0.3)
        return write_cues((), 0, 0)

    # Channels

    async def channel(self, device, what, base, url, antenna=False):
        """The playlist of what is on now. Only a channel that just started has to be waited for."""
        # An antenna sends no faster than it is watched, so every piece costs its own length in waiting.
        enough = 4 if antenna else 6
        async with self.lock:
            if self.current_channel(device, what) and self.running():
                self.seen = time.monotonic()
            else:
                await self._take(device, what, base)
                await self._stop()
                logger.info("Watch page: channel")
                self.live_hevc, self.live_since = None, time.monotonic()
                await self._run([
                    "-i", reach(url), "-map", "0:v:0", "-map", "0:a:0", *(FROM_ANTENNA if antenna else ("-c:v", "copy")),
                    "-c:a", "aac", "-b:a", "192k", "-ac", "2", "-f", "hls", "-hls_time", "2",
                    "-hls_list_size", "60", "-hls_start_number_source", "epoch",
                    "-hls_flags", "delete_segments+independent_segments+temp_file",
                    "-hls_segment_filename", "n%d.ts", "live.m3u8"], antenna)
            folder, process = self.folder, self.process
        made, deadline = folder / "live.m3u8", time.monotonic() + WAIT_SECONDS
        while time.monotonic() < deadline and process.returncode is None:
            if made.exists() and (text := made.read_text()).count("#EXTINF") >= enough:
                if self.live_hevc is None and folder is self.folder:
                    first = folder / re.search(r"^n\d+\.ts$", text, re.M)[0]
                    self.live_hevc = is_hevc(first.read_bytes())
                return small_pieces(text) if self.live_hevc else text
            await asyncio.sleep(0.15)
        try:
            refused = antenna and re.search(rb"\b(503|5XX)\b", (folder / "errors.txt").read_bytes())
        except OSError:
            refused = False
        async with self.lock:
            if self.process is process:
                await self._stop()
        raise self._says(NO_TUNER if refused else NO_CHANNEL)

    async def channel_ready(self, device, what, base, url, antenna=False):
        """How much of the video that a channel needs to start is there, from 0 to 1.

        The page asks this until it is 1, and only then gives the channel to the video element: Safari gives up
        on a playlist that takes long, and on one that is too short.
        """
        text = await self.channel(device, what, base, url, antenna)
        if not self.live_hevc or time.monotonic() - self.live_since > SLOWEST_START:
            return 1
        return min(sum(float(length) for length in re.findall(r"#EXTINF:([\d.]+)", text)) / HEAD_START, 1)

    def current_channel(self, device, what):
        return (self.device, self.what) == (device, what) and self.folder is not None

    def channel_piece(self, device, what, number):
        if not self.current_channel(device, what):
            return None
        self.seen = time.monotonic()
        path = self.folder / f"n{number}.ts"
        return path if path.exists() else None

    async def channel_small_mp4(self, device, what, number=None):
        """(description, video) of a piece of a channel in HEVC. Without a number, of the newest piece."""
        if number is None and self.current_channel(device, what):
            number = max((int(path.stem[1:]) for path in self.folder.glob("n*.ts")), default=None)
        path = number is not None and self.channel_piece(device, what, number)
        if not path:
            return None
        try:
            return await repack(path)
        except ValueError:                  # just deleted, or broken: the player goes on with the next one
            return None


# ---- The addresses -------------------------------------------------------------------------------

LIST, TS, MP4, VTT = "application/vnd.apple.mpegurl", "video/mp2t", "video/mp4", "text/vtt"
NEVER_SAVED = {"Cache-Control": "no-store"}
DEVICE = re.compile(r"[a-z0-9]{8,40}")
DIGITS = re.compile(r"[0-9]{1,15}")
_START_MAX = 7 * 86400


class SmallReplies(GZipMiddleware):
    """Compresses replies, but not video: that is compressed already, and players want its size."""

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and scope["path"].startswith("/watch/"):
            await self.app(scope, receive, send)
        else:
            await super().__call__(scope, receive, send)


def _reply(content, kind):
    if content is None:
        raise HTTPException(404, "Nothing here")
    return Response(content, media_type=kind, headers=NEVER_SAVED)


def _file(path):
    if path is None:
        raise HTTPException(404, "Nothing here")
    return FileResponse(path, media_type=TS, headers=NEVER_SAVED)


def routes(player, grown_up, manager, language, channel_path):
    """What the page's player asks for. manager() is IPTV Manager's address, language() a code and its name, and
    channel_path(key) the path of a channel, or None. grown_up is the check of who asks."""
    router = APIRouter(prefix="/watch/{device}", include_in_schema=False)

    def known_device(device: str):
        if not DEVICE.fullmatch(device):
            raise HTTPException(404, "No such device")
        return device

    def digits(*parts):
        if not all(DIGITS.fullmatch(part) for part in parts):
            raise HTTPException(404, "Nothing here")
        return parts

    def episode(series: str, episode: str):
        return ("episode", *digits(series, episode))

    def movie(movie: str):
        return ("movie", *digits(movie))

    Device = Depends(known_device)

    async def held(work):
        """The video element only learns that it failed. The page then asks for the message."""
        try:
            return await work
        except CantWatch as exc:
            raise HTTPException(503, str(exc))

    def add_file(name, path, depend, stream):
        """The same player addresses for an episode and for a movie. stream(base, what) is IPTV Manager's file."""

        async def open_master(device: str = Device, what: tuple = Depends(depend), start: float = 0):
            base, (code, spoken) = await asyncio.to_thread(lambda: (manager(), language()))
            start = min(max(start, 0), _START_MAX) if start == start else 0
            info = await held(player.episode(device, what, base, stream(base, what), code, start))
            return _reply(master(info, start if start < info["length"] - 5 else 0, code, spoken), LIST)

        async def video(device: str = Device, what: tuple = Depends(depend), start: float = 0):
            info = player.current(device, what)
            return _reply(info and playlist(info, start), LIST)

        async def words_list(device: str = Device, what: tuple = Depends(depend)):
            info = player.current(device, what)
            return _reply(info and playlist(info, words=True), LIST)

        def in_range(number, device, what):
            info = player.current(device, what)
            if info is None or not 0 <= number < len(info["starts"]):
                raise HTTPException(404, "Nothing here")

        async def opening(device: str = Device, what: tuple = Depends(depend)):
            return _reply(await held(player.opening(device, what)), MP4)

        async def piece(number: int, device: str = Device, what: tuple = Depends(depend)):
            in_range(number, device, what)
            return _file(await held(player.piece(device, what, number)))

        async def small(number: int, device: str = Device, what: tuple = Depends(depend)):
            in_range(number, device, what)
            made = await held(player.small_mp4(device, what, number))
            return _reply(made and made[1], MP4)

        async def cues(number: int, device: str = Device, what: tuple = Depends(depend)):
            in_range(number, device, what)
            return _reply(await player.words(device, what, number), VTT)

        for suffix, endpoint, extra in (
            ("/master.m3u8", open_master, {"dependencies": [Depends(grown_up)]}),
            ("/video.m3u8", video, {}),
            ("/words.m3u8", words_list, {}),
            ("/init.mp4", opening, {}),
            ("/{number}.ts", piece, {}),
            ("/{number}.m4s", small, {}),
            ("/{number}.vtt", cues, {}),
        ):
            endpoint.__name__ = name + "_" + suffix.strip("/").replace(".", "_").replace("{", "").replace("}", "")
            router.add_api_route(path + suffix, endpoint, methods=["GET"], **extra)

    add_file("episode", "/series/{series}/{episode}", episode,
             lambda base, what: f"{base}/api/tv/series/{what[1]}/episodes/{what[2]}/stream")
    add_file("movie", "/movie/{movie}", movie,
             lambda base, what: f"{base}/api/tv/movies/{what[1]}/stream")

    async def on_channel(work, device, key):
        base, path = await asyncio.to_thread(lambda: (manager(), channel_path(key)))
        if not path:
            raise HTTPException(404, "No such channel")
        if path.startswith("http"):         # an antenna channel, straight from the HDHomeRun
            return await held(work(device, ("channel", key), base, path, True))
        return await held(work(device, ("channel", key), base, base + path))

    @router.get("/channel/{key}/ready", dependencies=[Depends(grown_up)])
    async def channel_ready(key: str, device: str = Device):
        return {"ready": await on_channel(player.channel_ready, device, key)}

    @router.get("/channel/{key}/live.m3u8", dependencies=[Depends(grown_up)])
    async def channel_list(key: str, device: str = Device):
        return _reply(await on_channel(player.channel, device, key), LIST)

    @router.get("/channel/{key}/n{number}.ts")
    async def channel_piece(key: str, number: int, device: str = Device):
        return _file(player.channel_piece(device, ("channel", key), number))

    @router.get("/channel/{key}/init.mp4")
    async def channel_opening(key: str, device: str = Device):
        made = await player.channel_small_mp4(device, ("channel", key))
        return _reply(made and made[0], MP4)

    @router.get("/channel/{key}/n{number}.m4s")
    async def channel_small_piece(key: str, number: int, device: str = Device):
        made = await player.channel_small_mp4(device, ("channel", key), number)
        return _reply(made and made[1], MP4)

    @router.get("/message")
    async def message(device: str = Device):
        return {"message": player.message(device)}

    @router.post("/stop")
    async def stop(device: str = Device):
        await player.stop(device)
        return {"ok": True}

    return router
