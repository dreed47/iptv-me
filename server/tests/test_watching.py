import asyncio
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from types import SimpleNamespace

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
import watching
from fastapi.testclient import TestClient

IPAD, PHONE = "a" * 16, "b" * 16
STREAMS = [
    {"index": 0, "codec_type": "video", "codec_name": "h264", "pix_fmt": "yuv420p"},
    {"index": 1, "codec_type": "audio", "codec_name": "ac3", "tags": {"language": "fre"}},
    {"index": 2, "codec_type": "audio", "codec_name": "aac", "tags": {"language": "eng"}},
    {"index": 3, "codec_type": "subtitle", "codec_name": "subrip", "tags": {"language": "eng"}},
]
TIMES = [n * 6.0 for n in range(100)]


class FakePlayer(watching.Player):
    """Makes its pieces at once, without ffmpeg."""

    def __init__(self, **parts):
        super().__init__(**{"room": lambda base: True, "index": lambda url: (TIMES, 600.0, False),
                            "streams": self.found, **parts})
        self.found_streams, self.exit, self.errors, self.commands = STREAMS, None, "", []

    async def found(self, url):
        return self.found_streams

    async def _run(self, arguments, antenna=False):
        if not antenna:
            await self._free()
        self.commands.append(arguments)
        if self.work is None:
            self.work = watching.Path(tempfile.mkdtemp())
        self.runs += 1
        self.folder = self.work / str(self.runs)
        self.folder.mkdir()
        self.process = SimpleNamespace(returncode=self.exit, terminate=lambda: None, kill=lambda: None, wait=self._ended)
        if self.exit:
            (self.folder / "errors.txt").write_text(self.errors)
            return
        if self.what[0] == "channel":
            (self.folder / "live.m3u8").write_text("#EXTM3U\n" + "#EXTINF:2,\nn7.ts\n" * 6)
            (self.folder / "n7.ts").write_bytes(b"news")
        else:
            for n in range(self.first, self.first + 4):
                (self.folder / f"{n}.ts").write_bytes(b"piece %d" % n)
            (self.folder / "words.vtt").write_text("WEBVTT\n\n00:01.000 --> 00:03.000\nHello\n\n00:07.000 --> 00:08.000\nBye\n")

    async def _ended(self):
        return 0


class RulesTest(unittest.TestCase):
    def test_pieces_start_at_keyframes_about_six_seconds_apart(self):
        self.assertEqual(watching.group([0, 2, 4, 5.6, 7, 11.2, 30]), [0.0, 5.6, 11.2, 30])

    def test_sound_in_the_language_without_commentary(self):
        sounds = [{"index": 1, "codec_type": "audio", "tags": {"language": "ger"}},
                  {"index": 2, "codec_type": "audio", "tags": {"language": "eng", "title": "Commentary"}},
                  {"index": 3, "codec_type": "audio", "tags": {"LANGUAGE": "en-US"}}]
        self.assertEqual(watching.pick_sound(sounds, "en")["index"], 3)
        self.assertEqual(watching.pick_sound(sounds[:2], "en")["index"], 1)
        self.assertIsNone(watching.pick_sound([], "en"))

    def test_full_subtitles_come_before_forced_ones_and_pictures_are_left_out(self):
        def words(index, codec="subrip", language="eng", **more):
            return {"index": index, "codec_type": "subtitle", "codec_name": codec, "tags": {"language": language}, **more}
        streams = [words(1, "hdmv_pgs_subtitle"), words(2, disposition={"forced": 1}),
                   words(3, disposition={"hearing_impaired": 1}), words(4, language="spa"), words(5)]
        self.assertEqual(watching.pick_subtitles(streams, "en")["index"], 5)
        self.assertEqual(watching.pick_subtitles(streams[:3], "en")["index"], 3)
        self.assertIsNone(watching.pick_subtitles(streams[:1], "en"))

    def test_a_video_that_a_browser_cannot_play_is_refused(self):
        for video in ({"codec_name": "mpeg4"}, {"codec_name": "h264", "pix_fmt": "yuv420p10le"}):
            with self.assertRaises(ValueError):
                watching.describe([{"index": 0, "codec_type": "video", **video}], [0.0], 10, False, "en")

    def test_playlist_covers_the_whole_episode(self):
        info = watching.describe(STREAMS, [0.0, 6.0, 12.5], 20.0, False, "en")
        text = watching.playlist(info, 7)
        self.assertIn("#EXTINF:6.000,\n0.ts\n#EXTINF:6.500,\n1.ts\n#EXTINF:7.500,\n2.ts\n#EXT-X-ENDLIST", text)
        self.assertIn("#EXT-X-TARGETDURATION:8\n", text)
        self.assertIn("TIME-OFFSET=7.000", text)
        self.assertIn("2.vtt", watching.playlist(info, words=True))
        self.assertIn('SUBTITLES="words"', watching.master(info, 0, "en", "English"))
        self.assertNotIn("SUBTITLES", watching.master({**info, "words": None}, 0, "en", "English"))

    def test_cues(self):
        cues = watching.read_cues("WEBVTT\n\n00:01.000 --> 00:03.500\nOne\nmore\n\n01:00:07.000 --> 01:00:08.000\nTwo\n\n00:0")
        self.assertEqual(cues, {(1.0, 3.5, "One\nmore"), (3607.0, 3608.0, "Two")})
        text = watching.write_cues(cues, 0, 6)
        self.assertIn("00:00:01.000 --> 00:00:03.500\nOne\nmore", text)
        self.assertNotIn("Two", text)

    def test_split_mp4(self):
        def box(kind, size=4):
            return struct.pack(">I4s", 8 + size, kind) + bytes(size)
        head, video = watching.split_mp4(box(b"ftyp") + box(b"moov") + box(b"moof") + box(b"mdat") + box(b"mfra"))
        self.assertEqual((head, video), (box(b"ftyp") + box(b"moov"), box(b"moof") + box(b"mdat")))
        with self.assertRaises(ValueError):
            watching.split_mp4(box(b"ftyp"))


class PageTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(tmp.cleanup)
        self.folder, self.player = tmp.name, FakePlayer()
        self.open()

    def open(self):
        self.http = TestClient(main.create_app(
            self.folder, "http://manager.test", movie_pause=0, player=self.player,
            antenna=lambda base: [{"number": "13.1", "name": "KIDS", "url": "http://10.0.0.9:5004/auto/v13.1"}]))
        self.http.__enter__()
        self.addCleanup(self.http.__exit__, None, None, None)

    def get(self, path, device=IPAD):
        return self.http.get(f"/watch/{device}/{path}")

    def message(self, device=IPAD):
        return self.get("message", device).json()["message"]

    def test_the_page(self):
        reply = self.http.get("/watch")
        self.assertEqual(reply.status_code, 200)
        self.assertIn("watch.webmanifest", reply.text)
        self.assertEqual(self.http.get("/static/watch.webmanifest").json()["start_url"], "/watch")

    def test_an_episode_plays_from_its_place(self):
        reply = self.get("series/5/77/master.m3u8?person=1&start=100")
        self.assertEqual((reply.status_code, reply.headers["cache-control"]), (200, "no-store"))
        self.assertIn("video.m3u8?start=100.000", reply.text)
        self.assertEqual(self.player.url, "http://manager.test/api/tv/series/5/episodes/77/stream")
        self.assertIn("0:2", self.player.commands[0])          # the English sound
        self.assertIn("99.ts", self.get("series/5/77/video.m3u8?start=100").text)
        self.assertEqual(self.get("series/5/77/16.ts").content, b"piece 16")
        self.assertEqual(self.player.runs, 1)
        self.assertEqual(self.get("series/5/77/50.ts").content, b"piece 50")
        self.assertEqual(self.player.runs, 2)
        self.assertEqual(self.get("series/5/77/100.ts").status_code, 404)

    def test_a_movie_plays_from_its_place(self):
        reply = self.get("movie/11/master.m3u8?person=1&start=100")
        self.assertEqual(reply.status_code, 200)
        self.assertEqual(self.player.url, "http://manager.test/api/tv/movies/11/stream")
        self.assertEqual(self.player.what, ("movie", "11"))
        self.assertEqual(self.get("movie/11/16.ts").content, b"piece 16")
        self.assertEqual(self.get("movie/nope/master.m3u8?person=1").status_code, 404)

    def test_subtitles(self):
        self.get("series/5/77/master.m3u8?person=1")
        self.assertIn("Hello", self.get("series/5/77/0.vtt").text)
        text = self.get("series/5/77/1.vtt").text
        self.assertIn("Bye", text)
        self.assertNotIn("Hello", text)

    def test_only_a_grown_up_can_start_something(self):
        kids = self.http.post("/api/people", json={"name": "Little", "kids": True}).json()
        kid = next(p["id"] for p in kids["people"] if p["kids"]) if "people" in kids else kids["id"]
        for path in ("series/5/77/master.m3u8", "movie/11/master.m3u8", "channel/18/live.m3u8", "channel/18/ready"):
            self.assertGreaterEqual(self.get(f"{path}?person={kid}").status_code, 400)
        self.assertEqual(self.player.runs, 0)

    def test_odd_addresses(self):
        self.assertEqual(self.get("message", "../x").status_code, 404)
        self.assertEqual(self.get("message", "SHOUTING").status_code, 404)
        self.assertEqual(self.get("series/5/x7/master.m3u8?person=1").status_code, 404)
        self.assertEqual(self.get("channel/nope/live.m3u8?person=1").status_code, 404)
        self.assertEqual(self.get("channel/nope/ready?person=1").status_code, 404)
        self.assertEqual(self.get("series/5/77/0.ts").status_code, 404)       # nothing was started
        self.assertEqual(self.get("series/5/77/master.m3u8?person=1&start=nan").status_code, 200)

    def test_all_streams_in_use(self):
        def busy(url):
            raise urllib.error.HTTPError(url, 429, "busy", {}, None)
        self.player._index = busy
        self.assertEqual(self.get("series/5/77/master.m3u8?person=1").status_code, 503)
        self.assertEqual(self.message(), watching.BUSY)
        self.player._index = lambda url: (TIMES, 600.0, False)
        self.assertEqual(self.get("series/5/77/master.m3u8?person=1").status_code, 200)
        self.assertEqual(self.message(), "")

    def test_a_second_device_waits_for_the_first(self):
        self.get("series/5/77/master.m3u8?person=1")
        self.assertEqual(self.get("series/5/78/master.m3u8?person=1", PHONE).status_code, 503)
        self.assertEqual(self.message(PHONE), watching.ELSEWHERE)
        self.assertEqual(self.get("series/5/77/0.ts").status_code, 200)
        self.http.post(f"/watch/{PHONE}/stop")                 # someone else's stop changes nothing
        self.assertEqual(self.get("series/5/77/1.ts").status_code, 200)
        self.player.seen -= watching.IDLE_SECONDS + 1
        self.assertEqual(self.get("series/5/78/master.m3u8?person=1", PHONE).status_code, 200)
        self.assertEqual(self.get("series/5/77/1.ts").status_code, 404)
        self.assertEqual(self.message(), watching.TAKEN)

    def test_stop_lets_go_of_everything(self):
        self.get("series/5/77/master.m3u8?person=1")
        work = self.player.work
        self.assertEqual(self.http.post(f"/watch/{IPAD}/stop").status_code, 200)
        self.assertFalse(work.exists())
        self.assertFalse(self.player.running())

    def test_an_episode_that_fails_gives_up_with_a_message(self):
        self.player.exit = 1
        self.get("series/5/77/master.m3u8?person=1")
        self.assertEqual(self.get("series/5/77/0.ts").status_code, 503)
        self.assertEqual(self.message(), watching.NO_EPISODE)

    def test_an_antenna_channel_needs_none_of_the_providers_streams(self):
        self.assertEqual(self.get("channel/ant:13.1/live.m3u8?person=1").status_code, 404)       # no antenna yet
        with mock.patch("nearby.tuners", return_value=None):
            self.assertEqual(self.http.put("/api/source/antenna", json={"address": "10.0.0.9"}).status_code, 200)
        self.player._room = lambda base: False
        reply = self.get("channel/ant:13.1/live.m3u8?person=1")
        self.assertEqual(reply.status_code, 200, reply.text)
        self.assertIn("http://10.0.0.9:5004/auto/v13.1", self.player.commands[0])
        self.assertIn("libx264", self.player.commands[0])
        self.assertEqual(self.get("channel/ant:13.1/n7.ts").content, b"news")
        self.assertEqual(self.get("channel/ant:99.9/live.m3u8?person=1").status_code, 404)

    def test_video_is_not_compressed(self):
        self.assertEqual(self.http.get("/watch").headers.get("content-encoding"), "gzip")
        reply = self.get("series/5/77/master.m3u8?person=1")
        self.assertNotIn("content-encoding", reply.headers)
        self.assertNotIn("content-encoding", self.get("series/5/77/video.m3u8").headers)


class PlayerTest(unittest.IsolatedAsyncioTestCase):
    async def test_a_channel(self):
        player, what = FakePlayer(), ("channel", "18")
        self.addAsyncCleanup(player.close)
        self.assertIn("n7.ts", await player.channel(IPAD, what, "", "http://manager.test/auto/v18"))
        await player.channel(IPAD, what, "", "http://manager.test/auto/v18")
        self.assertEqual(player.runs, 1)
        self.assertEqual(player.channel_piece(IPAD, what, 7).read_bytes(), b"news")
        self.assertIsNone(player.channel_piece(IPAD, what, 8))
        self.assertIsNone(player.channel_piece(PHONE, what, 7))

    async def test_a_channel_that_fails(self):
        player = FakePlayer()
        self.addAsyncCleanup(player.close)
        player.exit = 1
        with self.assertRaises(watching.CantWatch):
            await player.channel(IPAD, ("channel", "18"), "", "http://manager.test/auto/v18")
        self.assertEqual(player.message(IPAD), watching.NO_CHANNEL)

    async def test_an_antenna_channel_without_a_free_tuner(self):
        player, ask = FakePlayer(), (IPAD, ("channel", "ant:5.1"), "", "http://10.0.0.9:5004/auto/v5.1")
        self.addAsyncCleanup(player.close)
        player.exit = 1
        for player.errors, antenna, message in (
                ("Server returned 5XX Server Error reply", True, watching.NO_TUNER),
                ("HTTP error 503 Service Unavailable", True, watching.NO_TUNER),
                ("Connection refused", True, watching.NO_CHANNEL),
                ("Server returned 5XX Server Error reply", False, watching.NO_CHANNEL)):
            with self.assertRaises(watching.CantWatch):
                await player.channel(*ask, antenna)
            self.assertEqual(player.message(IPAD), message)


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "needs ffmpeg")
class RealTest(unittest.IsolatedAsyncioTestCase):
    """With ffmpeg, on a small film made for the test."""

    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        words = os.path.join(tmp.name, "words.srt")
        with open(words, "w") as out:
            for n in range(45):
                out.write(f"{n + 1}\n00:00:{n:02},200 --> 00:00:{n:02},900\nLine {n}\n\n")
        cls.films = {}
        for name in ("film.mkv", "film.mp4"):
            path = os.path.join(tmp.name, name)
            subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=160x90:r=24", "-f", "lavfi", "-i", "sine",
                            "-i", words, "-t", "45", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "48",
                            "-bf", "2", "-c:a", "ac3", "-c:s", "srt" if name.endswith("mkv") else "mov_text",
                            "-metadata:s:s:0", "language=eng", path], check=True)
            with open(path, "rb") as film:
                cls.films["/" + name] = film.read()

        class Films(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *_):
                pass

            def do_GET(self):
                if self.path.endswith(".ts"):           # a channel, which never ends
                    self.send_response(200)
                    self.send_header("Connection", "close")
                    self.end_headers()
                    self.wfile.write(cls.films[self.path])
                    self.wfile.flush()
                    cls.over.wait(30)
                    return
                film, wanted = cls.films[self.path], self.headers.get("Range")
                first, last = (wanted.removeprefix("bytes=").split("-") if wanted else ("0", ""))
                first, last = int(first), min(int(last or len(film)), len(film) - 1)
                self.send_response(206 if wanted else 200)
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Content-Length", str(last - first + 1))
                if wanted:
                    self.send_header("Content-Range", f"bytes {first}-{last}/{len(film)}")
                self.end_headers()
                try:
                    self.wfile.write(film[first:last + 1])
                except OSError:
                    pass

        cls.over = threading.Event()
        server = ThreadingHTTPServer(("127.0.0.1", 0), Films)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cls.addClassCleanup(server.server_close)
        cls.addClassCleanup(server.shutdown)
        cls.addClassCleanup(cls.over.set)
        cls.base = f"http://127.0.0.1:{server.server_port}"

    def frames(self, path):
        made = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "packet=pts_time", "-of", "csv=p=0",
                               str(path)], capture_output=True, text=True, check=True).stdout
        return sorted(float(line.strip(",")) for line in made.split())

    async def test_a_channel_in_hevc_becomes_small_mp4(self):
        encoders = subprocess.run(["ffmpeg", "-v", "error", "-encoders"], capture_output=True, text=True).stdout
        if "libx265" not in encoders:
            self.skipTest("needs libx265")
        self.addCleanup(self.films.pop, "/hevc.ts", None)
        self.films["/hevc.ts"] = subprocess.run(
            ["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=160x90:r=24", "-f", "lavfi", "-i", "sine", "-t", "60",
             "-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=none:keyint=48:min-keyint=48",
             "-pix_fmt", "yuv420p10le", "-c:a", "ac3", "-f", "mpegts", "pipe:1"], capture_output=True, check=True).stdout
        player, what = watching.Player(room=lambda base: True), ("channel", "9")
        self.addAsyncCleanup(player.close)
        ask, shares = (IPAD, what, self.base, self.base + "/hevc.ts"), []
        while not shares or shares[-1] < 1:
            shares.append(await player.channel_ready(*ask))
            self.assertLess(len(shares), 400)
            await asyncio.sleep(0.05)
        self.assertEqual(shares, sorted(shares))
        text = await player.channel(*ask)
        self.assertIn('#EXT-X-MAP:URI="init.mp4"', text)
        self.assertEqual(text.count("#EXT-X-MAP"), 1)
        self.assertIn("#EXT-X-TARGETDURATION:12\n", text)
        self.assertNotIn(".ts", text)
        numbers = [int(line[1:-4]) for line in text.splitlines() if line.endswith(".m4s")]
        self.assertGreaterEqual(len(numbers), 20)        # 40 seconds
        head, _ = await player.channel_small_mp4(IPAD, what)
        self.assertIn(b"hvc1", head)
        self.assertIsNone(await player.channel_small_mp4(IPAD, what, 1))
        self.assertIsNone(await player.channel_small_mp4(PHONE, what))
        shown = []
        for number in numbers[:3]:
            _, video = await player.channel_small_mp4(IPAD, what, number)
            path = os.path.join(player.work, "piece.mp4")
            with open(path, "wb") as out:
                out.write(head + video)
            shown += self.frames(path)
        self.assertEqual(len(shown), 45 + 48 + 48)      # the film itself starts with a piece of 45
        for one, two in zip(shown, shown[1:]):
            self.assertAlmostEqual(two - one, 1 / 24, delta=0.01)

    async def test_a_channel_in_h264_stays_as_it_is(self):
        self.addCleanup(self.films.pop, "/plain.ts", None)
        self.films["/plain.ts"] = subprocess.run(
            ["ffmpeg", "-v", "error", "-i", "pipe:0", "-map", "0:v", "-map", "0:a", "-c", "copy", "-f", "mpegts", "pipe:1"],
            input=self.films["/film.mkv"], capture_output=True, check=True).stdout
        player = watching.Player(room=lambda base: True)
        self.addAsyncCleanup(player.close)
        text = await player.channel(IPAD, ("channel", "9"), self.base, self.base + "/plain.ts")
        self.assertIn(".ts", text)
        self.assertNotIn("m4s", text)
        self.assertNotIn("#EXT-X-MAP", text)

    async def test_an_antenna_channel_is_converted_for_a_browser(self):
        self.addCleanup(self.films.pop, "/antenna.ts", None)
        self.films["/antenna.ts"] = subprocess.run(
            ["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=720x480:r=30000/1001", "-f", "lavfi", "-i", "sine", "-t", "20",
             "-vf", "setdar=4/3,setfield=tff", "-c:v", "mpeg2video", "-b:v", "3M", "-flags", "+ildct+ilme", "-g", "15",
             "-c:a", "ac3", "-f", "mpegts", "pipe:1"], capture_output=True, check=True).stdout
        player, what = watching.Player(room=lambda base: False), ("channel", "ant:3.2")
        self.addAsyncCleanup(player.close)
        text = await player.channel(IPAD, what, self.base, self.base + "/antenna.ts", True)
        first = int(next(line[1:-3] for line in text.splitlines() if line.endswith(".ts")))
        shape = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height,field_order,sample_aspect_ratio",
                                "-of", "default=nw=1", str(player.channel_piece(IPAD, what, first))],
                               capture_output=True, text=True, check=True).stdout.split()
        for wanted in ("codec_name=h264", "codec_name=aac", "width=640", "height=480", "sample_aspect_ratio=1:1", "field_order=progressive"):
            self.assertIn(wanted, shape)

    async def test_pieces_fit_together_from_any_place(self):
        for name in self.films:
            with self.subTest(name):
                player, what = watching.Player(room=lambda base: True), ("episode", "1", name)
                info = await player.episode(IPAD, what, self.base, self.base + name, "en", 20.0)
                self.assertEqual(info["starts"], [0.0, 6.0, 12.0, 18.0, 24.0, 30.0, 36.0, 42.0])
                for n in (3, 4, 0, 1, 7):
                    frames = self.frames(await player.piece(IPAD, what, n))
                    self.assertAlmostEqual(frames[0], n * 6 + watching.OFFSET, delta=0.03)
                    self.assertAlmostEqual(len(frames), 72 if n == 7 else 144, delta=1)
                self.assertIn("Line 43\n", await player.words(IPAD, what, 7))
                work = player.work
                await player.close()
                self.assertFalse(work.exists())


if __name__ == "__main__":
    unittest.main()
