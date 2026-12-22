package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * "Spider-Man is ready to watch", on whatever screen is open, when a download finishes.
 * While Marquee is on screen, the Marquee server's download queue (GET /downloads) is read each time the server sends a
 * "download" event. A download that turns ready, or leaves the queue nearly done, is announced. Any download counts,
 * wherever it was started. Nothing runs while Marquee is in the background.
 */
object DoneWatch : Application.ActivityLifecycleCallbacks {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var started = 0
    private var app: Application? = null
    /** Queue key → (title, percent), as last seen in the queue and not yet ready */
    private var watching: Map<String, Pair<String, Int>> = emptyMap()

    fun init(a: Application) { app = a; a.registerActivityLifecycleCallbacks(this) }

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) job = scope.launch {
            // the server says when the queue changes; a slow look covers a lost event
            val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            var events: Job? = null
            try {
                while (isActive) {
                    if (events == null && MarqueeServer.connected) events = MarqueeServer.events(this) { if (it == "download" || it == "connected") poke.trySend(Unit) }
                    if (Downloads.any) check()
                    kotlinx.coroutines.withTimeoutOrNull(5 * 60_000L) { poke.receive() }
                }
            } finally { events?.cancel() }
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (--started <= 0) { started = 0; job?.cancel(); job = null }
    }

    private suspend fun check() {
        val now = try { Downloads.queue() } catch (err: Exception) { LogFile.failed("DoneWatch.check", err); return } // why: no answer: checked again on the next tick
        val keys = now.map { it.key }.toSet()
        for (e in now) if (e.state == "ready" && e.key in watching) announce(e.title)
        // a finished download leaves a queue without a word: one that was nearly done is taken as finished
        for ((key, w) in watching) if (key !in keys && w.second >= 95) announce(w.first)
        watching = now.filter { it.state != "ready" }.associate { it.key to (it.title to it.percent) }
    }

    private fun announce(title: String) { app?.let { Toast.makeText(it, "✓ $title is ready to watch", Toast.LENGTH_LONG).show() } }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
