package io.github.dreed47.iptvme

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

data class Channel(val number: String, val name: String)

/** How far behind live to play. More cushion rides out longer provider drops. */
enum class Preset(val label: String, val seconds: Int, val hint: String) {
    FAST("Fast", 3, "Starts quickly. May stop more."),
    BALANCED("Balanced", 15, "Short wait. Fewer stops."),
    SMOOTH("Smooth", 30, "Longest wait. Fewest stops."),
}

object Server {
    private val base = BuildConfig.SERVER.trimEnd('/')

    /** Blocking: call off the main thread. */
    fun channels(): List<Channel> {
        val c = URL("$base/lineup.json").openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = 15_000
        try {
            check(c.responseCode == 200) { "IPTV Manager answered ${c.responseCode}" }
            return parseLineup(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    fun streamUrl(channel: Channel, preset: Preset) =
        "$base/auto/v${channel.number}?cushion=${preset.seconds}"
}

fun parseLineup(json: String): List<Channel> {
    val a = JSONArray(json)
    return (0 until a.length()).map { a.getJSONObject(it) }
        .map { Channel(it.getString("GuideNumber"), cleanName(it.getString("GuideName"))) }
        .sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
}

/** "US: MOTORTREND HD" -> "MOTORTREND HD". Provider prefixes and small-letter tags are noise on a TV. */
fun cleanName(raw: String): String =
    raw.replace(Regex("^(24/7|[A-Z&]{2,5}): *(: *)?"), "")
        .replace(Regex("[\\u1D2C-\\u1D6A]+"), "")
        .trim().ifEmpty { raw }
