package com.notdxbi.dxbi.tv.marquee

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.notdxbi.dxbi.tv.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's own log, kept on disk so it survives crashes and reboots and can be pulled with adb
 * (tools/logs/pull.sh). Android's own `logcat` does the writing: this app's process only, 5 files of 1 MB
 * (marquee.log and marquee.log.1 to .4), the oldest dropped. Runs on release builds too.
 * A crash is appended to the file directly, since logcat may be too slow to take it before the app dies.
 */
object LogFile {
    private const val TAG = "MarqueeLog"
    private const val RESTARTS = 5

    @Volatile
    private var file: File? = null

    fun init(app: Application) {
        val dir = (app.getExternalFilesDir("logs") ?: File(app.filesDir, "logs")).also { it.mkdirs() }
        val log = File(dir, "marquee.log").also { file = it }
        installCrashHandler(log)
        Log.i(TAG, "start v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${Build.MODEL} sdk ${Build.VERSION.SDK_INT}")
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { Log.i(TAG, "screen ${a.javaClass.simpleName} open") }
            override fun onActivityPaused(a: Activity) { Log.i(TAG, "screen ${a.javaClass.simpleName} close") }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // off the main thread: logcat runs until the app's process ends; started again a few times if it exits early
        Thread({
            repeat(RESTARTS) {
                try {
                    ProcessBuilder("logcat", "--pid=${android.os.Process.myPid()}", "-v", "threadtime", "-f", log.absolutePath, "-r", "1024", "-n", "4")
                        .redirectErrorStream(true).start().waitFor()
                } catch (e: Exception) {
                    Log.w(TAG, "logcat: ${e.javaClass.simpleName}")
                }
                try { Thread.sleep(5_000) } catch (_: InterruptedException) { return@Thread }
            }
        }, "LogFile").apply { isDaemon = true }.start()
    }

    private fun installCrashHandler(log: File) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                FileOutputStream(log, true).use { out ->
                    out.write("$time FATAL ${t.name}: ${Log.getStackTraceString(e)}\n".toByteArray())
                    out.fd.sync()
                }
            } catch (_: Throwable) {}
            previous?.uncaughtException(t, e)
        }
    }

    /** "host" of a stream address, for the log: never the path or query (they can carry keys) */
    fun host(url: String): String = try { java.net.URI(url).host ?: "?" } catch (_: Exception) { "?" }
}
