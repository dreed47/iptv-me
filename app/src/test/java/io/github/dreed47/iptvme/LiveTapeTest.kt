package io.github.dreed47.iptvme

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Everything here happens in a temporary folder, never in the app's own. */
class LiveTapeTest {
    private lateinit var folder: File
    private val tapes = mutableListOf<LiveTape>()

    @Before fun make() { folder = Files.createTempDirectory("tape-test").toFile() }
    @After fun clean() { tapes.forEach { it.close() }; folder.deleteRecursively() }

    /** Gives out what the test puts in, like a live channel. */
    private class Hose : Feed {
        val queue = LinkedBlockingQueue<ByteArray>()
        var opened = 0
        @Volatile var closed = false
        private var rest = ByteArray(0)
        override fun open() { opened++; closed = false }
        override fun read(into: ByteArray, at: Int, length: Int): Int {
            if (rest.isEmpty()) rest = queue.poll(5, TimeUnit.SECONDS) ?: throw IOException("dry")
            if (rest.isEmpty()) return -1
            val n = minOf(length, rest.size)
            rest.copyInto(into, at, 0, n)
            rest = rest.copyOfRange(n, rest.size)
            return n
        }
        override fun close() { closed = true }
    }

    /** One second of video: ten packets, each with a clock, filled with a number that tells them apart. */
    private fun packet(ms: Long, pid: Int = 256): ByteArray {
        val p = ByteArray(188) { ((ms / 100 * 7 + it) % 251).toByte() }
        val t = (ms * 90) and ((1L shl 33) - 1)
        p[0] = 0x47; p[1] = (pid shr 8).toByte(); p[2] = pid.toByte(); p[3] = 0x30; p[4] = 7; p[5] = 0x10
        p[6] = (t shr 25).toByte(); p[7] = (t shr 17).toByte(); p[8] = (t shr 9).toByte(); p[9] = (t shr 1).toByte(); p[10] = (t shl 7).toByte()
        return p
    }
    private fun second(s: Int) = (0 until 10).map { packet(s * 1000L + it * 100) }.reduce(ByteArray::plus)
    private fun seconds(r: IntRange) = r.map(::second).reduce(ByteArray::plus)

    private fun tape(feed: Feed, limits: TapeLimits = TapeLimits(minBytes = 1), free: () -> Long = { 10L shl 30 }) =
        LiveTape(feed, folder, limits, free).also { tapes += it }

    private fun LiveTape.Reader.take(n: Int): ByteArray {
        val out = ByteArray(n)
        var at = 0
        while (at < n) { val g = read(out, at, n - at); if (g < 0) return out.copyOf(at); at += g }
        return out
    }
    private fun until(what: String, test: () -> Boolean) {
        repeat(500) { if (test()) return; Thread.sleep(10) }
        fail("never: $what")
    }

    // --- the clock ---

    @Test fun `the clock works however the bytes are cut`() {
        val bytes = seconds(0..9)
        for (cut in listOf(1, 5, 11, 12, 13, 187, 188, 189, 1000)) {
            val c = TsClock()
            var at = 0
            while (at < bytes.size) { val n = minOf(cut, bytes.size - at); c.scan(bytes, at, n, at.toLong()); at += n }
            assertTrue(c.works)
            assertEquals("cut $cut", 9900, c.msAt(bytes.size.toLong()))
            assertEquals("cut $cut", 5000, c.msAt(5 * 1880L))
            assertEquals("cut $cut", 5 * 1880L, c.offsetAt(5000))
            assertEquals(0, c.offsetAt(-400))
        }
    }

    @Test fun `it finds its place when the stream starts inside a packet`() {
        val c = TsClock()
        val bytes = ByteArray(100) + seconds(0..3)
        c.scan(bytes, 0, bytes.size, 0)
        assertEquals(3900, c.msAt(bytes.size.toLong()))
        assertEquals(100 + 1880L, c.offsetAt(1000))
    }

    @Test fun `time goes on when the channel's clock wraps, jumps or starts over`() {
        val wrap = (1L shl 33) / 90
        val c = TsClock()
        var at = 0L
        for (ms in listOf(wrap - 200, wrap - 100, wrap, wrap + 100, 90_000_000, 90_000_100, 50, 150)) {
            c.scan(packet(ms), 0, 188, at); at += 188
        }
        assertTrue(c.msAt(at) in 495..505)
    }

    @Test fun `another program's clock doesn't count until ours is gone`() {
        val c = TsClock()
        var at = 0L
        fun give(p: ByteArray) { c.scan(p, 0, 188, at); at += 188 }
        for (i in 0..9) { give(packet(i * 100L)); give(packet(9000 + i * 100L, 300)) }
        assertEquals(900, c.msAt(at))
        for (i in 0..60) give(packet(20_000 + i * 100L, 300))
        assertTrue(c.msAt(at) > 1500)
    }

    // --- the tape ---

    @Test fun `without a pause the player gets the connection itself`() {
        val hose = Hose()
        val r = tape(hose).Reader()
        r.open()
        hose.queue += seconds(0..3)
        assertArrayEquals(seconds(0..3), r.take(4 * 1880))
        assertEquals(1, hose.opened)
        hose.queue += ByteArray(0)
        assertEquals(-1, r.read(ByteArray(10), 0, 10))
        r.close()
        assertTrue(hose.closed)
        assertEquals(0, folder.list()!!.size)
    }

    @Test fun `no byte is lost or doubled when saving starts`() {
        val hose = Hose()
        val t = tape(hose)
        val r = t.Reader()
        r.open()
        hose.queue += seconds(0..9)
        r.take(10 * 1880)
        t.shows(4000)
        assertTrue(t.record(4000))
        hose.queue += seconds(10..19)
        assertArrayEquals(seconds(10..19), r.take(10 * 1880))
        until("saved") { t.endMs == 19_900L }
        assertEquals("the file has no name, so nothing can be left behind", 0, folder.list()!!.size)
        // Going back reaches what was on the screen, though the player had read past it.
        val back = t.Reader(4000)
        back.open()
        assertArrayEquals(seconds(4..19), back.take(16 * 1880))
        back.close()
        assertFalse("saving goes on", hose.closed)
        t.close()
        until("closed") { hose.closed }
    }

    @Test fun `memory holds only what the player has yet to show`() {
        val hose = Hose()
        val t = tape(hose)
        val r = t.Reader()
        r.open()
        for (s in 0..59) { hose.queue += second(s); r.take(1880); t.shows(s * 1000L - 10_000) }
        assertTrue(t.startMs in 44_000..46_000)
    }

    @Test fun `the file is used in a circle`() {
        val hose = Hose()
        val t = tape(hose, TapeLimits(minBytes = 1, maxBytes = 50 * 1880L + 77))
        val r = t.Reader()
        r.open()
        hose.queue += seconds(0..1)
        r.take(2 * 1880)
        assertTrue(t.record(1000))
        for (s in 2..300) {
            hose.queue += second(s)
            assertArrayEquals("second $s", second(s), r.take(1880))
            t.shows(s * 1000L)
        }
        assertFalse(t.ended)
        val back = t.Reader(290_000)
        back.open()
        assertArrayEquals(seconds(290..300), back.take(11 * 1880))
    }

    @Test fun `a long pause stops saving, frees the stream, and still plays`() {
        val hose = Hose()
        val t = tape(hose, TapeLimits(minutes = 1, minBytes = 1))
        val r = t.Reader()
        r.open()
        hose.queue += seconds(0..4)
        r.take(5 * 1880)
        t.shows(2000)
        assertTrue(t.record(2000))
        assertTrue(t.secondsLeft() in 50..60)
        for (s in 5..100) hose.queue += second(s)
        until("ended") { t.ended }
        until("stream free") { hose.closed }
        assertEquals(0, t.secondsLeft())
        val saved = r.take(200 * 1880)
        assertArrayEquals(seconds(5..62).copyOf(saved.size), saved)
        assertTrue(t.endMs in 61_000..63_000)
        assertEquals(-1, r.read(ByteArray(10), 0, 10))
    }

    @Test fun `a full file stops saving and keeps what is waiting`() {
        val hose = Hose()
        val t = tape(hose, TapeLimits(minBytes = 1, maxBytes = 20 * 1880L))
        val r = t.Reader()
        r.open()
        hose.queue += seconds(0..4)
        r.take(5 * 1880)
        t.shows(4000)
        t.record(4000)
        for (s in 5..60) hose.queue += second(s)
        until("ended") { t.ended }
        assertArrayEquals(seconds(5..19), r.take(100 * 1880))
    }

    @Test fun `a channel without a clock, or a TV without room, can't pause`() {
        val hose = Hose()
        val t = tape(hose)
        val r = t.Reader()
        r.open()
        hose.queue += ByteArray(5000)
        r.take(5000)
        assertFalse(t.record(0))
        assertFalse(t.recording)

        val other = Hose()
        val full = tape(other, TapeLimits()) { 520L shl 20 }
        val q = full.Reader()
        q.open()
        other.queue += seconds(0..4)
        q.take(5 * 1880)
        assertFalse(full.record(0))
        other.queue += second(5)
        assertArrayEquals("it plays on", second(5), q.take(1880))
    }

    @Test fun `a lost connection ends the tape, not the picture`() {
        val hose = object : Feed {
            val inner = Hose()
            override fun open() = inner.open()
            override fun close() = inner.close()
            override fun read(into: ByteArray, at: Int, length: Int) =
                if (inner.queue.isEmpty() && broken) throw IOException("gone") else inner.read(into, at, length)
            @Volatile var broken = false
        }
        val t = tape(hose)
        val r = t.Reader()
        r.open()
        hose.inner.queue += seconds(0..4)
        r.take(5 * 1880)
        t.shows(3000)
        t.record(3000)
        hose.broken = true
        hose.inner.queue += second(5)
        assertArrayEquals(second(5), r.take(9 * 1880))
        assertTrue(t.ended)
    }

    @Test fun `asking again plays from what is on the screen`() {
        val hose = Hose()
        val t = tape(hose)
        val r = t.Reader()
        r.open()
        hose.queue += seconds(0..9)
        r.take(10 * 1880)
        t.shows(6000)
        t.record(6000)
        r.close()
        r.open()
        assertEquals(1, hose.opened)
        assertArrayEquals(seconds(6..9), r.take(4 * 1880))
    }

    @Test fun `closing lets a waiting player go`() {
        val hose = Hose()
        val t = tape(hose)
        val r = t.Reader()
        r.open()
        hose.queue += seconds(0..1)
        r.take(2 * 1880)
        t.record(1000)
        var said: Exception? = null
        val waiting = Thread { try { r.read(ByteArray(10), 0, 10) } catch (e: IOException) { said = e } }.apply { start() }
        Thread.sleep(50)
        t.close()
        waiting.join(2000)
        assertTrue(said is IOException)
    }
}
