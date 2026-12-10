package dev.icaruslab.marquee.marquee

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import dev.icaruslab.marquee.BuildConfig
import dev.icaruslab.marquee.BuildConfigVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings > App > Updates (full build only): checks the newest GitHub release when the user presses, downloads the
 * APK that matches this install's processor, checks its sha256 and hands it to Android's installer.
 * No background polling (the feed allows 60 calls an hour per address).
 */
object Updater {
    private const val TAG = "MarqueeUpdate"
    private const val PROD_ID = "dev.icaruslab.marquee"
    internal const val PREFS = "updater"
    internal const val REOPEN_UNTIL = "reopen_until"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The Dev app (.dev) must never install the production APK */
    val available get() = BuildConfig.APPLICATION_ID == PROD_ID && BuildConfig.UPDATE_FEED.isNotEmpty()

    /** Called on the main thread whenever [desc] or [button] changed: the Settings page draws again */
    var onChange: (() -> Unit)? = null

    private class Found(val version: String, val name: String, val url: String, val size: Long, val sha256: String)

    private enum class Phase { IDLE, CHECKING, CURRENT, FOUND, DOWNLOADING, INSTALLING, ERROR }
    private var phase = Phase.IDLE
    private var found: Found? = null
    private var checkedAt = 0L
    private var percent = 0
    private var error = ""

    fun desc(): String = when (phase) {
        Phase.IDLE -> "Check for a new version"
        Phase.CHECKING -> "Checking…"
        Phase.CURRENT -> "Up to date · checked ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(checkedAt))}"
        Phase.FOUND -> "${found?.version} available · ${"%.1f".format((found?.size ?: 0) / 1048576.0)} MB"
        Phase.DOWNLOADING -> "Downloading… $percent%"
        Phase.INSTALLING -> "Handing over to the installer…"
        Phase.ERROR -> error
    }

    fun button(): String = if (phase == Phase.FOUND) "Install" else "Check"

    fun press(context: Context) {
        val app = context.applicationContext
        when (phase) {
            Phase.CHECKING, Phase.DOWNLOADING, Phase.INSTALLING -> return
            Phase.FOUND -> install(app)
            else -> check(app)
        }
    }

    private fun set(p: Phase, msg: String = "") { phase = p; error = msg; onChange?.invoke() }

    // ---- Check ----
    private fun check(ctx: Context) {
        set(Phase.CHECKING)
        scope.launch {
            try {
                val abi = abi(ctx)
                val installed = BuildConfigVersion.name(ctx)
                // one fetch; the asset is picked while parsing, off the main thread
                val (tag, f) = Api.read(BuildConfig.UPDATE_FEED) { j ->
                    val t = j.optString("tag_name").removePrefix("v")
                    val want = "marquee-$abi-v$t.apk"
                    val assets = j.optJSONArray("assets")
                    var pick: Found? = null
                    for (i in 0 until (assets?.length() ?: 0)) {
                        val a = assets!!.getJSONObject(i)
                        if (a.optString("name") == want) pick = Found(t, want, a.optString("browser_download_url"), a.optLong("size"), a.optString("digest").removePrefix("sha256:").lowercase())
                    }
                    t to pick
                }
                if (tag.isEmpty()) throw IllegalStateException("The release has no version")
                checkedAt = System.currentTimeMillis()
                Timber.tag(TAG).i("check: installed $installed, latest $tag, abi $abi, asset ${f?.name ?: "none"}, feed ${hostOf(BuildConfig.UPDATE_FEED)}")
                when {
                    !newer(tag, installed) -> set(Phase.CURRENT)
                    f == null -> set(Phase.ERROR, "$tag is out, but not for this TV's processor")
                    else -> { found = f; set(Phase.FOUND) }
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w("check failed: ${e.javaClass.simpleName} ${e.message}")
                set(Phase.ERROR, "Couldn't check: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** True when [a] is a higher dotted version than [b], compared number by number (0.3.10 > 0.3.9) */
    private fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** The processor of the installed build (its native code folder), so an arm32 install stays arm32 */
    private fun abi(ctx: Context): String {
        val dir = ctx.applicationInfo.nativeLibraryDir ?: ""
        return when {
            dir.endsWith("/arm64") -> "arm64"
            dir.endsWith("/arm") -> "arm32"
            else -> if (Process.is64Bit()) "arm64" else "arm32"
        }
    }

    private fun hostOf(url: String) = Request.Builder().url(url).build().url.host

    // ---- Install ----
    private fun install(ctx: Context) {
        val f = found ?: return
        // "Install unknown apps" is a per-app TV setting from Android 8: send the user there once (older Androids have one global switch)
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            Timber.tag(TAG).i("install not allowed yet: opening the unknown-apps setting")
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { ctx.startActivity(i) } catch (_: Exception) {
                try { ctx.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
            Toast.makeText(ctx, "Turn on \"Install unknown apps\" for Marquee, then press Install again", Toast.LENGTH_LONG).show()
            return
        }
        percent = 0
        set(Phase.DOWNLOADING)
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { download(ctx, f) }
                set(Phase.INSTALLING)
                withContext(Dispatchers.IO) { commit(ctx, apk) }
            } catch (e: Exception) {
                Timber.tag(TAG).w("install failed: ${e.javaClass.simpleName} ${e.message}")
                set(Phase.ERROR, "Update failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Saves the APK in the cache (old ones removed first) and checks its sha256 against the release's digest */
    private suspend fun download(ctx: Context, f: Found): File {
        ctx.cacheDir.listFiles { x -> x.name.startsWith("marquee-") && x.name.endsWith(".apk") }?.forEach { it.delete() }
        // no digest, no install: nothing else vouches for the file
        if (f.sha256.length != 64) throw IllegalStateException("The release has no checksum")
        val out = File(ctx.cacheDir, f.name)
        val md = MessageDigest.getInstance("SHA-256")
        // a copy of the app's client without its disk cache: a 40 MB APK doesn't belong there
        val client = Api.http.newBuilder().cache(null).build()
        client.newCall(Request.Builder().url(f.url).header("User-Agent", "Marquee").build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("${r.code} from ${hostOf(f.url)}")
            val total = r.body!!.contentLength().takeIf { it > 0 } ?: f.size
            var done = 0L
            var shown = -1
            r.body!!.byteStream().use { inp -> out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n); md.update(buf, 0, n); done += n
                    val p = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                    if (p != shown) { shown = p; withContext(Dispatchers.Main) { percent = p; onChange?.invoke() } }
                }
            } }
            Timber.tag(TAG).i("downloaded $done bytes from ${hostOf(f.url)}")
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        val ok = got == f.sha256
        Timber.tag(TAG).i("sha256 ${if (ok) "ok" else "MISMATCH"}")
        if (!ok) { out.delete(); throw IllegalStateException("The download didn't match its checksum") }
        return out
    }

    /** One full-install session over this app; the answer comes to [UpdateReceiver] */
    private fun commit(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(apk.length())
            // Marquee lives on the Sony's adopted USB drive: the update asks to stay there
            setInstallLocation(PackageInfo.INSTALL_LOCATION_PREFER_EXTERNAL)
            // an update of our own app needs no extra tap beyond the TV's Install? screen where the OS allows that
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            apk.inputStream().use { inp -> s.openWrite("marquee.apk", 0, apk.length()).use { o -> inp.copyTo(o); s.fsync(o) } }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java).setPackage(ctx.packageName), flags)
            // the new version reopens Marquee once it is in place (ReopenReceiver), only after an update started here
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(REOPEN_UNTIL, System.currentTimeMillis() + 10 * 60_000).commit()
            Timber.tag(TAG).i("session $id committed")
            s.commit(pi.intentSender)
        }
    }

    /** The installer's answer, called by [UpdateReceiver] */
    internal fun result(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        Timber.tag(TAG).i("session status $status $msg")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val next = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (next != null) ctx.startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // on success Android restarts the app with the new version: nothing to show
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(REOPEN_UNTIL).apply()
                Toast.makeText(ctx, "Update failed: $msg", Toast.LENGTH_LONG).show()
                set(Phase.ERROR, "Update failed: ${msg.ifEmpty { "status $status" }}")
            }
        }
    }
}

/** Receives the installer's status for [Updater] (declared in the full build's manifest, not exported) */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.result(context, intent)
}

/**
 * After Marquee replaced itself from the Updates row, Android leaves the TV on its home screen: this opens Marquee
 * again. It acts only within 10 minutes of an update started in the app, so an install from a computer never opens it.
 */
class ReopenReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences(Updater.PREFS, Context.MODE_PRIVATE)
        val until = prefs.getLong(Updater.REOPEN_UNTIL, 0)
        prefs.edit().remove(Updater.REOPEN_UNTIL).apply()
        if (System.currentTimeMillis() > until) return
        val pm = context.packageManager
        val open = pm.getLeanbackLaunchIntentForPackage(context.packageName) ?: pm.getLaunchIntentForPackage(context.packageName) ?: return
        Timber.tag("MarqueeUpdate").i("updated: reopening")
        try { context.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Timber.tag("MarqueeUpdate").w("reopen failed: ${e.javaClass.simpleName}") }
    }
}
