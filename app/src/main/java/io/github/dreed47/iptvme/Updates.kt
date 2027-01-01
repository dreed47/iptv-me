package io.github.dreed47.iptvme

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel as Queue
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The oldest settings server this app works with. Raise it when the app starts to need something new from the server. */
const val NEEDS_SERVER = "0.17"

private const val CHECK_MILLIS = 6 * 3600_000L
private const val RETRY_MILLIS = 15 * 60_000L
private const val PRESS_MILLIS = 60_000L
private const val MAX_FEED_BYTES = 1_000_000
private const val MAX_APK_BYTES = 100_000_000L
private const val NOTE_LINES = 9

/** A published version. [apk] is null when there is no file this app would trust. */
data class Release(val version: String, val notes: String, val apk: Apk?)

data class Apk(val url: String, val bytes: Long, val sha256: String)

/** "v0.18" as [0, 18]. Null for anything that isn't a plain version, so it never counts as newer. */
private fun numbers(version: String): List<Int>? =
    if (Regex("v?[0-9]{1,6}(\\.[0-9]{1,6}){0,3}").matches(version)) version.removePrefix("v").split(".").map { it.toInt() } else null

fun newer(version: String, than: String): Boolean {
    val a = numbers(version) ?: return false
    val b = numbers(than) ?: return false
    for (i in 0 until maxOf(a.size, b.size)) {
        val step = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
        if (step != 0) return step > 0
    }
    return false
}

/** Where GitHub lists releases of every kind. [feed] tells about the newest official one only. */
fun betaFeed(feed: String) = feed.removeSuffix("/latest") + "?per_page=10"

/** The newest release of any kind in GitHub's list. */
fun newestOf(json: String): String {
    val plain = JSONArray(json).objects().filter { !it.optBoolean("draft") && numbers(it.optString("tag_name")) != null }
    return plain.reduceOrNull { a, b -> if (newer(b.getString("tag_name"), a.getString("tag_name"))) b else a }?.toString()
        ?: throw JSONException("No release")
}

/** Reads GitHub's answer about the newest release. The file must be in [files], the folder of this app's own releases. */
fun parseRelease(json: String, files: String): Release {
    val o = JSONObject(json)
    val tag = o.getString("tag_name")
    if (numbers(tag) == null) throw JSONException("No plain version number")
    val apk = o.optJSONArray("assets")?.objects()?.find { it.optString("name") == "iptv-me.apk" }?.let {
        val url = it.optString("browser_download_url")
        val bytes = it.optLong("size")
        val sha256 = it.optString("digest").removePrefix("sha256:").lowercase()
        if (url.startsWith(files) && ".." !in url && bytes in 1..MAX_APK_BYTES && Regex("[0-9a-f]{64}").matches(sha256)) Apk(url, bytes, sha256) else null
    }
    val lines = o.text("body").orEmpty().replace("\r", "").lines().map { it.trim() }.filter { it.isNotEmpty() }
    val notes = lines.take(NOTE_LINES).joinToString("\n") { it.take(200).replace(Regex("^[-*] "), "•  ").replace("`", "") }
    return Release(tag.removePrefix("v"), notes, apk)
}

/** Why an update did not happen, in words for the viewer. */
class UpdateProblem(message: String) : Exception(message)

/**
 * How long until the next question about updates. [age] is the time since the last one, null when there was none.
 * The app asks again when the viewer has just [opened] it or the last question had no [answer], though not at once.
 */
fun untilNextCheck(age: Long?, opened: Boolean, answer: Boolean): Long =
    if (age == null) 0 else ((if (opened || !answer) RETRY_MILLIS else CHECK_MILLIS) - age).coerceAtLeast(0)

/** Whether a press of "Check for updates" asks GitHub again. An [answer] from a moment ago is still good. */
fun asksAgain(age: Long?, answer: Boolean) = age == null || !answer || age >= PRESS_MILLIS

/** What the viewer reads after "Check for updates". Null when the update itself can open. [known] is the newest version. */
fun checkResult(answered: Boolean, known: Release?, mine: String): String? = when {
    !answered || known == null -> "No answer from GitHub. Check the internet connection, or try again later."
    !newer(known.version, mine) -> "You have the newest version, $mine."
    known.apk == null -> "Version ${known.version} isn't ready for TVs yet. Try again later."
    else -> null
}

/** Asks GitHub for a newer version and installs it when the viewer says so. GitHub learns nothing about this home. */
object Updates {
    @Volatile var known: Release? = null
        private set
    private var asked: Long? = null
    private var answered = false
    private var askedBeta = false

    /** Blocking. Asks when it is time to. The viewer has just [opened] the app, or it was open already. Returns how long to wait before the next time.
     *  A [beta] home is offered versions that aren't official yet. [pressed] means the viewer wants to know now. */
    @Synchronized fun look(context: Context, opened: Boolean, beta: Boolean, pressed: Boolean = false): Long {
        if (beta != askedBeta || (if (pressed) asksAgain(age(), answered) else untilNextCheck(age(), opened, answered) == 0L)) {
            askedBeta = beta
            // What an update that was cut off left behind. Later on, the file can be one that is being installed.
            if (asked == null) file(context).delete()
            answered = try {
                known = parseRelease(open(if (beta) betaFeed(BuildConfig.UPDATE_FEED) else BuildConfig.UPDATE_FEED) { feed ->
                    val body = feed.inputStream.use { it.readUpTo(MAX_FEED_BYTES + 1) }
                    if (body.size > MAX_FEED_BYTES) throw IOException("Too large")
                    String(body).let { if (beta) newestOf(it) else it }
                }, BuildConfig.UPDATE_FILES)
                true
            } catch (e: IOException) {               // also when nothing is published yet
                Log.i(LivePlayer.TAG, "update check failed: ${e.javaClass.simpleName}")
                false
            } catch (e: JSONException) {
                Log.i(LivePlayer.TAG, "update check: odd answer")
                false
            }
            asked = SystemClock.elapsedRealtime()
        }
        return untilNextCheck(age(), false, answered).coerceAtLeast(1_000)
    }

    /** Blocking. The viewer asks for a newer version. Returns what to tell, or null when [offer] has one. */
    fun check(context: Context, beta: Boolean): String? = synchronized(this) {
        look(context, opened = true, beta, pressed = true)
        checkResult(answered, known, BuildConfig.VERSION_NAME)
    }

    private fun age() = asked?.let { SystemClock.elapsedRealtime() - it }

    fun offer(): Release? = known?.takeIf { it.apk != null && newer(it.version, BuildConfig.VERSION_NAME) }

    /** The notes of the version that is running, until the viewer has seen them. A first install has no news. */
    fun news(context: Context): Release? {
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val seen = prefs.getString("seen", null)
        if (seen == null) prefs.edit().putString("seen", BuildConfig.VERSION_NAME).apply()
        return if (seen == null || seen == BuildConfig.VERSION_NAME) null else known?.takeIf { it.version == BuildConfig.VERSION_NAME && it.notes.isNotEmpty() }
    }

    fun newsSeen(context: Context) =
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putString("seen", BuildConfig.VERSION_NAME).apply()

    /** Downloads, checks and installs. The app closes when it works, so this returns only by throwing. Cancel it to stop. */
    suspend fun install(context: Context, apk: Apk, onProgress: (Int?) -> Unit): Nothing {
        val file = file(context)
        try {
            withContext(Dispatchers.IO) {
                download(apk, file, onProgress)
                check(context, file)
            }
            onProgress(null)
            hand(context, file)
        } catch (e: IOException) {
            Log.w(LivePlayer.TAG, "update failed: ${e.javaClass.simpleName}")
            throw UpdateProblem("Couldn't get the update. Check the internet connection and try again.")
        } finally {
            file.delete()
        }
    }

    private fun file(context: Context) = File(context.cacheDir, "update.apk")

    private inline fun <T> open(url: String, read: (HttpURLConnection) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("User-Agent", "update-check")
            if (connection.responseCode != 200) throw IOException("Answer ${connection.responseCode}")
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun java.io.InputStream.readUpTo(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private suspend fun download(apk: Apk, file: File, onProgress: (Int?) -> Unit) {
        val job = kotlin.coroutines.coroutineContext
        val hash = MessageDigest.getInstance("SHA-256")
        var got = 0L
        open(apk.url) { connection ->
            connection.inputStream.use { from ->
                file.outputStream().use { to ->
                    val buffer = ByteArray(65_536)
                    while (true) {
                        job.ensureActive()
                        val n = from.read(buffer)
                        if (n < 0) break
                        got += n
                        if (got > apk.bytes) break
                        hash.update(buffer, 0, n)
                        to.write(buffer, 0, n)
                        onProgress((got * 100 / apk.bytes).toInt())
                    }
                }
            }
        }
        if (got < apk.bytes) throw IOException("Cut short")
        if (got > apk.bytes || hash.digest().joinToString("") { "%02x".format(it) } != apk.sha256) {
            throw UpdateProblem("The download isn't the file that was published, so it wasn't installed. Try again later.")
        }
    }

    /** Android refuses a wrong file too. This finds it first, and says why in plain words. */
    private fun check(context: Context, file: File) {
        val packages = context.packageManager
        val mine = packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val its = packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
        if (its == null || its.packageName != context.packageName || PackageInfoCompat.getLongVersionCode(its) <= PackageInfoCompat.getLongVersionCode(mine)) {
            throw UpdateProblem("The published file isn't a newer IPTV Me, so it wasn't installed.")
        }
        // Some older TVs can't read this from a file. Android still compares the two itself.
        val signer = signers(its) ?: return
        if (signer != signers(mine)) {
            throw UpdateProblem("This copy was built by hand, so it can't update itself. Remove it and install the published app once.")
        }
    }

    private fun signers(info: PackageInfo): Set<String>? =
        info.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()?.takeIf { it.isNotEmpty() }

    private suspend fun hand(context: Context, file: File): Nothing {
        val installer = context.packageManager.packageInstaller
        val action = "${context.packageName}.INSTALL"
        val answers = Queue<Intent>(Queue.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { answers.trySend(intent) }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        var session = -1
        try {
            withContext(Dispatchers.IO) {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(context.packageName)
                params.setSize(file.length())
                // The viewer already chose Install here. Android 12 and later can then skip its own question.
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                session = installer.createSession(params)
                installer.openSession(session).use { open ->
                    open.openWrite("iptv-me", 0, file.length()).use { to ->
                        file.inputStream().use { it.copyTo(to) }
                        open.fsync(to)
                    }
                    val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val reply = PendingIntent.getBroadcast(
                        context, session, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT or mutable,
                    )
                    open.commit(reply.intentSender)
                }
            }
            while (true) {
                val answer = answers.receive()
                if (answer.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != session) continue
                val status = answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                Log.i(LivePlayer.TAG, "update: installer says $status")
                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION ->
                        IntentCompat.getParcelableExtra(answer, Intent.EXTRA_INTENT, Intent::class.java)
                            ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    PackageInstaller.STATUS_SUCCESS -> throw UpdateProblem("Installed. Close IPTV Me and open it again.")
                    PackageInstaller.STATUS_FAILURE_ABORTED -> throw UpdateProblem("Nothing was installed. You can try again.")
                    PackageInstaller.STATUS_FAILURE_STORAGE -> throw UpdateProblem("This TV has too little free space for the update.")
                    else -> throw UpdateProblem("This TV didn't accept the update (code $status).")
                }
            }
        } finally {
            context.unregisterReceiver(receiver)
            // Does nothing after the session has ended. It closes one that still waits for an answer.
            if (session >= 0) runCatching { installer.abandonSession(session) }
        }
    }
}

@Composable
fun UpdateScreen(release: Release, onClose: () -> Unit) {
    val context = LocalContext.current
    var going by remember { mutableStateOf(false) }
    var percent by remember { mutableStateOf<Int?>(0) }
    var problem by remember { mutableStateOf("") }
    val allowed = remember(going) { context.packageManager.canRequestPackageInstalls() }
    if (going) LaunchedEffect(Unit) {
        try {
            Updates.install(context, release.apk!!) { percent = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateProblem) {
            problem = e.message.orEmpty()
        } catch (e: Exception) {
            Log.w(LivePlayer.TAG, "update failed", e)
            problem = "The update didn't work. Try again later."
        }
        going = false
    }
    key(going) {
        if (going) MenuScreen(
            "Update to ${release.version}", listOf("Cancel" to { going = false }),
            percent?.let { "Getting the update: $it%" } ?: "Installing. The app closes when it is done. Then open IPTV Me again.",
        ) else MenuScreen(
            "Update to ${release.version}",
            listOf("Install" to { problem = ""; percent = 0; going = true }, "Later" to onClose),
            listOf(
                problem, "You have ${BuildConfig.VERSION_NAME}. What changed:", release.notes,
                if (allowed) "" else "The first time, your TV asks if IPTV Me may install apps. Choose Settings and turn on IPTV Me. Some TVs then close the app. Open it and choose Update again.",
            ).filter { it.isNotEmpty() }.joinToString("\n\n"),
        )
    }
}
