package io.github.dreed47.iptvme

import android.content.Context
import android.os.Build
import android.provider.Settings.Global
import java.util.UUID
import org.json.JSONObject

/** What this TV plays, for the page on the phone. A live channel sends only its name: the settings server knows the show. */
data class OnTv(
    val tv: String, val kind: String, val title: String, val id: String = "", val detail: String = "",
    val season: Int? = null, val episode: Int? = null,
    val pauses: Boolean = false,          // live TV that can pause. Older versions of the app can't
) {
    fun json(): JSONObject = JSONObject().put("tv", tv.take(60)).put("kind", kind).put("id", id).put("title", title.take(300))
        .put("detail", detail.take(300)).putOpt("season", season).putOpt("episode", episode)
        .put("pauses", pauses)

    companion object {
        /** A new one each time the app starts. It tells two TVs apart, and nothing else. */
        val run = UUID.randomUUID().toString()

        /** The server forgets a TV that says nothing for a few of these. */
        const val EVERY_MILLIS = 60_000L

        fun live(tv: String, p: Playing) =
            if (p.isGame) OnTv(tv, "game", p.heading, pauses = true) else OnTv(tv, "live", p.option.channel.name, p.option.channel.key, pauses = true)

        fun movie(tv: String, f: Feature) = OnTv(tv, "movie", f.title, f.id)

        fun episode(tv: String, show: Series, e: Episode) =
            OnTv(tv, "series", show.title, show.id, "Season ${e.season}, episode ${e.number}", e.season, e.number)
    }
}

/** The name this TV has in its own settings. */
fun tvName(context: Context): String = Global.getString(context.contentResolver, Global.DEVICE_NAME)?.trim().orEmpty().ifEmpty { Build.MODEL }
