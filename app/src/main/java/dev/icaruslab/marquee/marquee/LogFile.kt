package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import dev.icaruslab.marquee.BuildConfig
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

/**
 * The app's own log, kept on disk so it survives crashes and reboots and can be pulled with adb
 * (tools/logs/pull.sh). Everything logs through Timber (`Timber.tag("X").i("...")`); two trees take it:
 * one for logcat, one for the file. 5 files of 1 MB (marquee.log and marquee.log.1 to .4), the oldest dropped.
 * Runs on release builds too. Info, warnings and errors are always kept; debug and verbose lines only while
 * [debugLogging] is on (Settings → App → Debug logging; on by default in debug builds).
 * A crash is appended to the file directly, since the writer thread may be too slow to take it before the app dies.
 */
object LogFile {
    private const val TAG = "MarqueeLog"
    private const val KEY = "debug_logging"
    private const val MAX_BYTES = 1_048_576
    private const val FILES = 5 // marquee.log and .1 to .4
    private const val MAX_LINE = 16_000 // chars of one entry; keeps one entry well under the file size
    private const val QUEUE = 20_000

    @Volatile
    private var cached: Boolean? = null

    /** Debug and verbose lines are kept only while this is on. Stored in [Prefs]; the default is on in debug builds only */
    var debugLogging: Boolean
        get() = cached ?: Prefs.on(KEY, BuildConfig.DEBUG).also { if (Prefs.ready) cached = it }
        set(v) {
            cached = v
            Prefs.setOn(KEY, v)
            Timber.tag(TAG).i("debug logging ${if (v) "on" else "off"}")
        }

    private class Entry(val time: Long, val pid: Int, val tid: Int, val priority: Int, val tag: String?, val text: String)

    private val queue = LinkedBlockingQueue<Entry>(QUEUE)
    private val lock = Any()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private var dir: File? = null
    private var out: BufferedOutputStream? = null
    private var size = 0L
    private var started = false

    fun init(app: Application) {
        if (started) return
        started = true
        val folder = (app.getExternalFilesDir("logs") ?: File(app.filesDir, "logs")).also { it.mkdirs() }
        synchronized(lock) { dir = folder }
        Timber.plant(LogcatTree(), FileTree())
        Thread({ writer() }, "LogFile").apply { isDaemon = true }.start()
        installCrashHandler(app)
        Timber.tag(TAG).i("start v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${Build.MODEL} sdk ${Build.VERSION.SDK_INT}")
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { Timber.tag(TAG).i("screen ${a.javaClass.simpleName} open") }
            override fun onActivityPaused(a: Activity) { Timber.tag(TAG).i("screen ${a.javaClass.simpleName} close") }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    private fun wanted(priority: Int) = priority >= Log.INFO || debugLogging

    /** Logcat, as before: the same lines the stock tree would print, less the debug ones while the switch is off */
    private class LogcatTree : Timber.DebugTree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (wanted(priority)) super.log(priority, tag, message, t)
        }
    }

    /** The file: each line is put on a queue, the one writer thread takes it from there */
    private class FileTree : Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (!wanted(priority)) return
            val text = if (t == null) message else message + "\n" + Log.getStackTraceString(t)
            // a full queue (the writer stuck) drops the line: logging never blocks the caller
            queue.offer(Entry(System.currentTimeMillis(), Process.myPid(), Process.myTid(), priority, tag, text.take(MAX_LINE)))
        }
    }

    private fun writer() {
        val batch = ArrayList<Entry>()
        while (true) {
            try {
                batch.add(queue.take())
                queue.drainTo(batch)
                synchronized(lock) {
                    for (e in batch) append(line(e))
                    out?.flush()
                }
            } catch (_: InterruptedException) {
                return
            } catch (_: Throwable) { // why: a failed write loses this batch only; the next one tries again
                // a failed write (disk full, folder gone) loses this batch; the next one tries again
                synchronized(lock) { closeOut() }
            }
            batch.clear()
        }
    }

    private fun line(e: Entry): String {
        val level = when (e.priority) { Log.VERBOSE -> 'V'; Log.DEBUG -> 'D'; Log.INFO -> 'I'; Log.WARN -> 'W'; Log.ERROR -> 'E'; else -> 'A' }
        return "${stamp.format(Date(e.time))} ${e.pid} ${e.tid} $level ${e.tag ?: "Marquee"}: ${e.text}\n"
    }

    /** Writes one entry, rotating first when it would take marquee.log past 1 MB. Call with [lock] held */
    private fun append(text: String) {
        val bytes = text.toByteArray()
        val stream = out ?: openFile()
        if (size > 0 && size + bytes.size > MAX_BYTES) {
            rotate()
            append(text)
            return
        }
        stream.write(bytes)
        size += bytes.size
    }

    private fun openFile(): BufferedOutputStream {
        val f = File(dir!!, "marquee.log")
        size = f.length()
        return BufferedOutputStream(FileOutputStream(f, true), 8192).also { out = it }
    }

    private fun closeOut() {
        try { out?.close() } catch (_: Throwable) {} // why: cleanup: a failure to close changes nothing
        out = null
    }

    /** marquee.log.4 goes, .3 becomes .4, ... marquee.log becomes .1, and a new marquee.log starts */
    private fun rotate() {
        closeOut()
        val d = dir!!
        File(d, "marquee.log.${FILES - 1}").delete()
        for (n in FILES - 2 downTo 1) File(d, "marquee.log.$n").renameTo(File(d, "marquee.log.${n + 1}"))
        File(d, "marquee.log").renameTo(File(d, "marquee.log.1"))
        size = 0
    }

    private fun installCrashHandler(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                if (Diagnostics.available) Diagnostics.crashMark(app).writeText("${e.javaClass.simpleName} ${e.stackTrace.firstOrNull()}")
                synchronized(lock) {
                    // lines still waiting go first, so the file reads in order
                    val waiting = ArrayList<Entry>()
                    queue.drainTo(waiting)
                    for (w in waiting) append(line(w))
                    append(line(Entry(System.currentTimeMillis(), Process.myPid(), Process.myTid(), Log.ERROR, "AndroidRuntime",
                        "FATAL EXCEPTION in ${t.name}\n${Log.getStackTraceString(e)}".take(MAX_LINE))))
                    out?.flush()
                    syncFile()
                }
            } catch (_: Throwable) {} // why: the crash is reported to Android anyway; the log copy is best effort
            previous?.uncaughtException(t, e)
        }
    }

    /** The bytes to the disk itself, not just the system's cache: the app is about to die */
    private fun syncFile() {
        closeOut() // closing hands the bytes to the system; the reopened stream below syncs them
        FileOutputStream(File(dir!!, "marquee.log"), true).use { it.fd.sync() }
    }

    /** "host" of a stream address, for the log: never the path or query (they can carry keys) */
    /** A failure nobody sees on screen, logged with what failed and the error's kind (never its message, which can hold an address) */
    fun failed(what: String, e: Throwable) {
        // a cancelled job (the screen closed, the remote moved on) is not a failure, and it must go on cancelling
        if (e is kotlin.coroutines.cancellation.CancellationException) throw e
        val line = "$what failed: ${e.javaClass.simpleName}"
        Timber.tag("MarqueeFail").w(line)
        // sending a report must not report itself
        if (!what.startsWith("Diagnostics.") && !what.startsWith("LogReport.")) Diagnostics.problem(Diagnostics.Kind.ERROR, line)
    }

    /**
     * A field a source may leave out, read with [read]: absent ("" or a JSON null) is normal and reads as null;
     * a value that is there and can't be read is logged
     */
    fun <T> field(what: String, value: String?, read: (String) -> T): T? {
        if (value.isNullOrEmpty() || value == "null") return null
        return try { read(value) } catch (err: Exception) { failed(what, err); null } // why: an unreadable value reads as absent
    }

    fun host(url: String): String = try { java.net.URI(url).host ?: "?" } catch (err: Exception) { LogFile.failed("LogFile.host", err); "?" } // why: an unreadable value reads as the default
}
