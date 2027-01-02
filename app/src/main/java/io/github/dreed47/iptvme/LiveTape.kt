package io.github.dreed47.iptvme

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** Where the video comes from: the connection to IPTV Manager or the antenna box. */
interface Feed {
    fun open()
    fun read(into: ByteArray, at: Int, length: Int): Int      // -1 when it ends
    fun close()
}

/** How much a paused channel may save. */
data class TapeLimits(
    val minutes: Int = 30,
    val maxBytes: Long = 4L shl 30,
    val keepFree: Long = 500L shl 20,      // the TV needs room of its own
    val minBytes: Long = 64L shl 20,       // less than this isn't worth starting
    val memoryBytes: Long = 32L shl 20,
)

/**
 * Lets one connection to a live channel pause. At first the player reads the connection itself, and only the seconds it
 * hasn't shown yet stay in memory. After [record] a thread of its own keeps reading, into a file that is used in a circle,
 * and the player reads that file. The file has no name from the moment it exists, so its space comes back by itself, even
 * after a crash. A tape serves one connection: to go back to live, close it and start another.
 */
class LiveTape(
    private val feed: Feed,
    private val folder: File,
    private val limits: TapeLimits = TapeLimits(),
    private val free: () -> Long = { folder.usableSpace },
) {
    private val lock = Object()
    private val clock = TsClock()
    private val memory = ArrayDeque<ByteArray>()    // what the player read last, in pieces
    private var start = 0L                          // the first and last byte still here, counted from the start of the connection
    private var end = 0L
    private var playhead = 0L                       // what is on the screen, in the time of [clock]
    private var reading = false                     // the player's thread is inside the connection
    private var ready = false                       // the file holds everything from start to end
    private var closed = false
    private var capacity = 0L
    private var writer: RandomAccessFile? = null
    private var reader: RandomAccessFile? = null

    /** The channel is being saved, or was until saving [ended]. */
    var recording = false
        private set
    var ended = false
        private set

    /** Whether the channel carries a clock. Without one there is no telling what is where. */
    val hasClock get() = synchronized(lock) { clock.works }

    val startMs get() = synchronized(lock) { clock.msAt(start) }
    val endMs get() = synchronized(lock) { clock.msAt(end) }

    /** Tells the tape what is on the screen, so it never writes over that. Returns the same time. */
    fun shows(ms: Long): Long = synchronized(lock) { playhead = ms; ms }

    /** Starts saving from what is on the screen. False when this channel or this TV can't do that. */
    fun record(atMs: Long): Boolean = synchronized(lock) {
        if (recording) return true
        if (closed || !clock.works) return false
        capacity = minOf(limits.maxBytes, free() - limits.keepFree)
        if (capacity < limits.minBytes) return false
        playhead = atMs
        recording = true
        Thread(::pump, "live-tape").start()
        true
    }

    /** About how much longer a pause can last, in seconds. */
    fun secondsLeft(): Long = synchronized(lock) {
        if (!recording || ended) return 0
        val byTime = limits.minutes * 60_000L - (clock.msAt(end) - playhead)
        val ms = (clock.msAt(end) - clock.msAt(start)).coerceAtLeast(1)
        val bytesPerMs = ((end - start) / ms).coerceAtLeast(1)
        val byRoom = (capacity - (end - floor())) / bytesPerMs
        minOf(byTime, byRoom).coerceAtLeast(0) / 1000
    }

    fun close() = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    // --- saving ---

    private fun floor() = clock.offsetAt(playhead - KEEP_BEHIND_MS).coerceIn(start, end)

    private fun pump() {
        try {
            val saved = synchronized(lock) {
                while (reading && !closed) lock.wait()
                if (closed) return
                memory.toList()
            }
            openFile()
            var at = synchronized(lock) { end - saved.sumOf { it.size } }
            for (piece in saved) { put(piece, piece.size, at); at += piece.size }
            synchronized(lock) { memory.clear(); ready = true; lock.notifyAll() }
            val buffer = ByteArray(PIECE)
            while (true) {
                val n = feed.read(buffer, 0, buffer.size)
                if (n < 0) break
                val from = synchronized(lock) { if (closed || !makeRoom(n)) return; end }
                put(buffer, n, from)
                synchronized(lock) { clock.scan(buffer, 0, n, end); end += n; lock.notifyAll() }
            }
        } catch (_: Exception) {            // the connection or the storage gave up: what was saved still plays
        } finally {
            runCatching { feed.close() }
            synchronized(lock) {
                ended = true
                ready = true
                if (reader == null) start = end
                lock.notifyAll()
                while (!closed) runCatching { lock.wait() }      // the file lives until nobody needs it
            }
            runCatching { writer?.close() }
            reader?.let { r -> synchronized(r) { runCatching { r.close() } } }
        }
    }

    private fun openFile() {
        folder.mkdirs()
        val file = File.createTempFile("pause", ".ts", folder)
        try {
            val w = RandomAccessFile(file, "rw")
            writer = w
            val r = RandomAccessFile(file, "r")
            synchronized(lock) { reader = r }
        } finally {
            file.delete()
        }
    }

    /** False when saving has to stop: paused too long, or no room left. */
    private fun makeRoom(n: Int): Boolean {
        if (clock.msAt(end) - playhead >= limits.minutes * 60_000L) return false
        val first = end + n - capacity
        if (first > floor()) return false
        // The file only grows on its first time around.
        if (end - lastChecked > CHECK_BYTES) { lastChecked = end; if (!wrapped() && free() < limits.keepFree) return false }
        if (first > start) { start = first; clock.forget(start) }
        return true
    }

    private var lastChecked = 0L
    private var firstSaved = -1L
    private fun wrapped() = firstSaved >= 0 && end - firstSaved >= capacity

    private fun put(from: ByteArray, length: Int, offset: Long) {
        if (firstSaved < 0) firstSaved = offset
        val w = writer ?: throw IOException("no file")
        val at = (offset - firstSaved) % capacity
        val head = minOf(length.toLong(), capacity - at).toInt()
        w.seek(at)
        w.write(from, 0, head)
        if (head < length) { w.seek(0); w.write(from, head, length - head) }
    }

    // --- playing ---

    /** A player's place on the tape. Without [fromMs] it starts where the connection starts. */
    inner class Reader(private val fromMs: Long? = null) {
        private var at = -1L

        /** What time the last byte handed to the player has. */
        val ms get() = synchronized(lock) { if (at < 0 && fromMs != null) fromMs else clock.msAt(at.coerceAtLeast(0)) }

        fun open() {
            synchronized(lock) {
                if (closed) throw IOException("tape closed")
                if (recording) {
                    // The player asks again after it dropped what it held, so it needs that part once more.
                    at = clock.offsetAt(if (at < 0 && fromMs != null) fromMs else playhead).coerceIn(start, end)
                    return
                }
                at = 0
                start = 0
                end = 0
                memory.clear()
                clock.reset()
            }
            feed.open()
        }

        fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val n: Int
            synchronized(lock) {
                while (recording && (!ready || at >= end) && !ended && !closed) {
                    try { lock.wait() } catch (_: InterruptedException) { throw InterruptedIOException() }
                }
                if (closed) throw IOException("tape closed")
                if (recording) {
                    if (at >= end) return -1
                    if (at < start) throw IOException("no longer on the tape")
                    n = minOf(length.toLong(), end - at, capacity - (at - firstSaved) % capacity).toInt()
                } else {
                    reading = true
                    n = -1
                }
            }
            if (n >= 0) {
                val r = reader ?: throw IOException("no file")
                synchronized(r) { r.seek((at - firstSaved) % capacity); r.readFully(into, offset, n) }
                synchronized(lock) { at += n }
                return n
            }
            var got = -1
            try {
                got = feed.read(into, offset, length)
                return got
            } finally {
                synchronized(lock) {
                    reading = false
                    if (got > 0) { remember(into, offset, got); at = end }
                    lock.notifyAll()
                }
            }
        }

        /** The saving thread closes the connection once it has it. */
        fun close() {
            if (synchronized(lock) { !recording }) feed.close()
        }
    }

    /** Keeps what the player hasn't shown yet. */
    private fun remember(from: ByteArray, offset: Int, length: Int) {
        clock.scan(from, offset, length, end)
        memory.addLast(from.copyOfRange(offset, offset + length))
        end += length
        val needed = clock.offsetAt(playhead - KEEP_MEMORY_MS)
        while (memory.size > 1 && (start + memory.first().size <= needed || end - start > limits.memoryBytes)) {
            start += memory.removeFirst().size
        }
        clock.forget(start)
    }

    private companion object {
        const val PIECE = 128 * 1024
        const val CHECK_BYTES = 8L shl 20
        const val KEEP_BEHIND_MS = 30_000L
        const val KEEP_MEMORY_MS = 3_000L
    }
}

/**
 * Reads the clock that travels inside the video (the PCR of an MPEG transport stream), so a place in the bytes can be told
 * as a time. The times only go up, also when the channel's own clock jumps or starts over.
 */
class TsClock {
    private val head = ByteArray(12)
    private var inPacket = 0            // how much of the packet has passed
    private var pid = -1
    private var strangers = 0           // clocks of another program since the last one of ours
    private var last = -1L
    private var ticks = 0L              // 90 of these are a millisecond
    private var lastOffset = 0L
    private val offsets = ArrayDeque<Long>()
    private val times = ArrayDeque<Long>()

    val works get() = offsets.size > 1

    fun reset() {
        inPacket = 0; pid = -1; strangers = 0; last = -1; ticks = 0; lastOffset = 0
        offsets.clear(); times.clear()
    }

    /** [length] bytes that stand at [offset] in the stream. Every byte has to pass here once, in order. */
    fun scan(bytes: ByteArray, from: Int, length: Int, offset: Long) {
        var i = 0
        while (i < length) {
            if (inPacket == 0 && bytes[from + i] != SYNC) { i++; continue }
            if (inPacket < head.size) {
                head[inPacket++] = bytes[from + i++]
                if (inPacket == head.size) packet(offset + i - head.size)
            } else {
                val step = minOf(PACKET - inPacket, length - i)
                inPacket += step
                i += step
                if (inPacket == PACKET) inPacket = 0
            }
        }
    }

    private fun b(i: Int) = head[i].toInt() and 0xff

    private fun packet(offset: Long) {
        val hasClock = b(3) and 0x20 != 0 && b(4) >= 7 && b(5) and 0x10 != 0
        if (!hasClock) return
        val from = (b(1) and 0x1f shl 8) or b(2)
        val now = (b(6).toLong() shl 25) or (b(7).toLong() shl 17) or (b(8).toLong() shl 9) or (b(9).toLong() shl 1) or (b(10).toLong() shr 7)
        if (from != pid) {
            if (pid >= 0 && ++strangers < 50) return
            pid = from
            last = -1
        }
        strangers = 0
        val step = (now - last) and WRAP
        if (last >= 0 && step <= 10 * 90_000) ticks += step
        last = now
        lastOffset = offset
        val ms = ticks / 90
        if (times.isEmpty() || ms - times.last() >= 500) { offsets.addLast(offset); times.addLast(ms) }
    }

    fun msAt(offset: Long): Long {
        if (offsets.isEmpty()) return 0
        if (offset >= lastOffset) return ticks / 90
        val i = before(offsets, offset)
        if (i < 0) return times.first()
        val nextOffset = if (i + 1 < offsets.size) offsets[i + 1] else lastOffset
        val nextMs = if (i + 1 < times.size) times[i + 1] else ticks / 90
        if (nextOffset <= offsets[i]) return times[i]
        return times[i] + (nextMs - times[i]) * (offset - offsets[i]) / (nextOffset - offsets[i])
    }

    /** The start of a packet at or shortly before this time. */
    fun offsetAt(ms: Long): Long = offsets.getOrNull(before(times, ms).coerceAtLeast(0)) ?: 0

    /** Drops what lies before [offset], but for one place, so times in the first half second still work. */
    fun forget(offset: Long) {
        while (offsets.size > 2 && offsets[1] <= offset) { offsets.removeFirst(); times.removeFirst() }
    }

    /** The last one that isn't past [value], or -1. */
    private fun before(list: List<Long>, value: Long): Int {
        var low = 0
        var high = list.size
        while (low < high) { val mid = (low + high) / 2; if (list[mid] <= value) low = mid + 1 else high = mid }
        return low - 1
    }

    private companion object {
        const val SYNC: Byte = 0x47
        const val PACKET = 188
        const val WRAP = (1L shl 33) - 1
    }
}

/** What the player sees of a tape. */
@OptIn(UnstableApi::class)
class TapeSource(private val reader: LiveTape.Reader, private val from: DataSource, private val uri: Uri) : DataSource {
    override fun addTransferListener(listener: TransferListener) = Unit
    override fun getUri() = uri
    override fun getResponseHeaders(): Map<String, List<String>> = from.responseHeaders
    override fun open(spec: DataSpec): Long { reader.open(); return C.LENGTH_UNSET.toLong() }
    override fun read(into: ByteArray, offset: Int, length: Int) = reader.read(into, offset, length)
    override fun close() = reader.close()
}

/** The connection itself. What goes wrong there reaches the player unchanged. */
@OptIn(UnstableApi::class)
class SourceFeed(private val source: DataSource, private val uri: Uri) : Feed {
    override fun open() { source.open(DataSpec(uri)) }
    override fun read(into: ByteArray, at: Int, length: Int) = source.read(into, at, length)
    override fun close() = source.close()
}
