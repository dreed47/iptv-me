package io.github.dreed47.iptvme

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One listing. Times are seconds since 1970. */
data class Show(val start: Long, val end: Long, val title: String, val episode: String = "", val about: String = "")

/** Listings by [Channel.key], in time order and never overlapping. A channel without listings has no entry, or an empty one. */
typealias Guide = Map<String, List<Show>>

fun parseGuide(json: String): Guide {
    val channels = JSONObject(json).getJSONObject("channels")
    return channels.keys().asSequence().associateWith { key ->
        channels.getJSONArray(key).objects().map {
            Show(it.getLong("start"), it.getLong("end"), it.getString("title"), it.getString("episode"), it.getString("about"))
        }
    }
}

/** What is on, and what follows. Either can be missing. */
fun List<Show>.nowAndNext(now: Long): Pair<Show?, Show?> {
    val current = find { now >= it.start && now < it.end }
    return current to find { it.start >= (current?.end ?: now) }
}

/** "8:00 PM", in the TV's time zone. */
fun clock(seconds: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochSecond(seconds).atZone(zone).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))

/** One box in the guide grid. No [show] means there are no listings for that time. */
data class Cell(val start: Long, val end: Long, val show: Show?)

/** Covers all of [from] to [to] with boxes, filling the gaps between shows. */
fun cells(shows: List<Show>, from: Long, to: Long): List<Cell> = buildList {
    var at = from
    for (s in shows) {
        if (s.end <= at) continue
        if (s.start >= to) break
        if (s.start > at) add(Cell(at, s.start, null))
        add(Cell(maxOf(s.start, at), minOf(s.end, to), s))
        at = s.end
    }
    if (at < to) add(Cell(at, to, null))
}

/**
 * Where the viewer is in the guide: a [row], and a time [at] that says which show in that row.
 * The screen shows [WINDOW] seconds starting at [from], and [at] is always inside that.
 */
data class Spot(val row: Int, val at: Long, val from: Long) {
    /** Time has passed since the last key press: never stay on something that is over. */
    fun onTime(now: Long): Spot {
        val time = maxOf(at, now)
        val left = maxOf(from, halfHour(now))
        return Spot(row, time, if (time >= left + WINDOW) halfHour(time) else left)
    }

    fun left(shows: List<Show>, now: Long): Spot {
        val before = cells(shows, halfHour(now), end(now)).lastOrNull { it.end <= cell(shows, now).start && it.end > now } ?: return this
        val time = maxOf(before.start, now)
        return copy(at = time, from = minOf(from, halfHour(time)))
    }

    fun right(shows: List<Show>, now: Long): Spot {
        val time = cell(shows, now).end
        if (time >= end(now)) return this
        // Keep a half hour of what came before in view.
        return copy(at = time, from = if (time < from + WINDOW) from else halfHour(time) - HALF_HOUR)
    }

    fun cell(shows: List<Show>, now: Long) = cells(shows, halfHour(now), end(now)).let { all -> all.find { at < it.end } ?: all.last() }

    companion object {
        const val HALF_HOUR = 1800L
        const val WINDOW = 3 * HALF_HOUR

        fun halfHour(time: Long) = time - time % HALF_HOUR

        /** The guide stops a day ahead. */
        fun end(now: Long) = halfHour(now) + 24 * 3600

        fun start(row: Int, now: Long) = Spot(row, now, halfHour(now))
    }
}
