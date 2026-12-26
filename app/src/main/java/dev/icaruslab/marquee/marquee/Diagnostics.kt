package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.widget.Toast
import dev.icaruslab.marquee.BuildConfig
import dev.icaruslab.marquee.PlaybackBus
import dev.icaruslab.marquee.PlayerActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Sends the log report ([LogReport]) to Marquee's developer when something fails, only if the viewer said yes.
 * The first failure the viewer can see asks, once, and never over a video. After a yes, each new kind of failure,
 * caught errors included, sends one report per app version; "Send now" in Settings sends any time. Full build only.
 */
object Diagnostics {
    private const val TAG = "MarqueeLog"
    private const val URL = "https://marquee-reports.icaruslab.dev/v1/report"
    private const val MAX_BYTES = 240_000
    /** A failure's report waits this long, so the lines that follow it are in it */
    private const val SETTLE_MS = 5_000L
    private const val ASK_AFTER_MS = 2_500L
    const val ON = "send_diagnostics"
    private const val ASKED = "diagnostics_asked"
    private const val CRASH_MARK = "crashed"
    /** The failures already reported, each under the app version that reported it */
    private const val SENT = "diagnostics_sent"
    private const val APART_MS = 15_000L
    private const val MAX_PER_RUN = 10

    enum class Kind(val word: String) { PLAYER("player"), THUMBNAILS("thumbnails"), CRASH("crash"), ERROR("error"), MANUAL("manual") }

    /** One failure: its kind, and what tells it from another of that kind */
    class Failure(val kind: Kind, val what: String) {
        val key = "${BuildConfig.VERSION_NAME}|${kind.word}|${what.replace(Regex("\\d+"), "#")}".take(160)
    }

    val available get() = !BuildConfig.PLAY

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Application
    private var front = WeakReference<Activity>(null)
    /** Failures already taken up in this run, so a repeating one costs one look */
    private val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var nextSend = 0L
    private var queued = 0
    /** A failure the viewer has not been asked about yet */
    private var waiting: Failure? = null
    private var asking = false // why: one fact, the question is on screen; the flow's other state is `waiting`
    private val client by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build() }

    fun init(application: Application) {
        app = application
        if (!available) return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { front = WeakReference(a); askSoon() }
            override fun onActivityPaused(a: Activity) { if (front.get() === a) front.clear() }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // the last run ended in a crash: the file check is off the screen thread
        thread(name = "Diagnostics") {
            val mark = crashMark(app)
            if (mark.exists()) { val what = mark.readText(); mark.delete(); problem(Kind.CRASH, what) }
        }
    }

    /** Called by the crash handler as the app dies: the next run reports it */
    fun crashMark(context: Application) = File(context.filesDir, CRASH_MARK)

    /** Something failed. Safe from any thread; returns at once */
    fun problem(kind: Kind, what: String) {
        if (!available || !::app.isInitialized) return
        val failure = Failure(kind, what)
        if (!seen.add(failure.key)) return
        main.post {
            when {
                failure.key in Prefs.set(SENT) -> {}
                Prefs.on(ON, false) -> queue(failure)
                // a failure nobody saw on screen is no reason to ask
                kind != Kind.ERROR && !Prefs.on(ASKED, false) -> { waiting = failure; askSoon() }
                else -> seen.remove(failure.key)
            }
        }
    }

    /** Sends a little later, apart from the one before, and only so many in one run */
    private fun queue(failure: Failure) {
        if (queued >= MAX_PER_RUN) return
        queued++
        val now = android.os.SystemClock.uptimeMillis()
        val at = maxOf(now + SETTLE_MS, nextSend)
        nextSend = at + APART_MS
        // why: a time-out and a rate limit: the lines a failure sets off, and the drop box, give no event to wait for
        main.postDelayed({ send(failure.kind, failure.what, failure.key) }, at - now)
    }

    private fun askSoon() {
        if (waiting == null) return
        main.removeCallbacks(ask)
        // a moment's wait: a failed source is often followed by the next player at once
        // why: a debounce: the next player's opening, if there is one, has no event to wait for
        main.postDelayed(ask, ASK_AFTER_MS)
    }

    private val ask = Runnable {
        val failure = waiting ?: return@Runnable
        val a = front.get()
        if (asking || a == null || a is PlayerActivity || PlaybackBus.activePlayback != null || a.isFinishing) return@Runnable
        asking = true
        var looking = false // why: local to one dialog: its dismissal opens the report and is no answer
        fun answer(yes: Boolean) {
            waiting = null
            Prefs.setOn(ASKED, true)
            Prefs.setOn(ON, yes)
            Timber.tag(TAG).i("diagnostics " + if (yes) "allowed" else "declined")
            if (yes) send(failure.kind, failure.what, failure.key)
        }
        fun show(): AlertDialog = AlertDialog.Builder(a)
            .setTitle("Something went wrong")
            .setMessage("Is it okay to send diagnostics to help fix it? You can turn this off any time in Settings.")
            .setPositiveButton("Yes") { _, _ -> answer(true) }
            .setNegativeButton("No") { _, _ -> answer(false) }
            .setNeutralButton("See what's sent") { _, _ -> looking = true; LogReportView.show(a, "Close", failure = failure) { show() } }
            .setOnCancelListener { answer(false) }
            .setOnDismissListener { if (!looking) asking = false; looking = false }
            .show()
        show()
    }

    /** Builds the report and posts it, on its own background thread; a short note says it went */
    fun send(kind: Kind, what: String = "", key: String? = null) {
        thread(name = "Diagnostics") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val ok = try {
                val request = Request.Builder().url(URL)
                    .header("X-Report-Kind", kind.word)
                    .header("X-Report-Model", "${Build.MANUFACTURER} ${Build.MODEL}".filter { it.code in 32..126 })
                    .header("X-Report-Version", BuildConfig.VERSION_NAME)
                    .post(capped(LogReport.build(app, kind, what)).toRequestBody())
                    .build()
                client.newCall(request).execute().use { it.isSuccessful }
            } catch (err: Exception) { LogFile.failed("Diagnostics.send", err); false } // why: no network or no answer: the log stays on the TV
            Timber.tag(TAG).i("diagnostics ${kind.word}: " + if (ok) "sent" else "not sent")
            main.post {
                if (key != null) {
                    // only this version's are kept; one that did not get there may be tried again
                    if (ok) Prefs.setSetQuiet(SENT, Prefs.set(SENT).filter { it.startsWith("${BuildConfig.VERSION_NAME}|") }.toSet() + key)
                    else seen.remove(key)
                }
                // no note for an error nobody saw
                if (ok && kind != Kind.ERROR) Toast.makeText(app, "Diagnostics sent", Toast.LENGTH_SHORT).show()
                else if (kind == Kind.MANUAL) Toast.makeText(app, "The diagnostics couldn't be sent. Try again later.", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The report as bytes, the oldest log lines dropped until it fits; the header (up to the first log line) stays */
    private fun capped(lines: List<String>): ByteArray {
        val head = lines.indexOfLast { it.isEmpty() } + 1
        var room = MAX_BYTES - lines.subList(0, head).sumOf { it.toByteArray().size + 1 }
        var from = lines.size
        while (from > head) {
            room -= lines[from - 1].toByteArray().size + 1
            if (room < 0) break
            from--
        }
        return (lines.subList(0, head) + lines.subList(from, lines.size)).joinToString("\n").toByteArray()
    }
}
