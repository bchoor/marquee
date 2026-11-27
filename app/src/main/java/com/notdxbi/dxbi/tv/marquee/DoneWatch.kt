package com.notdxbi.dxbi.tv.marquee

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
 * "Spider-Man is ready to watch", on whatever screen is open, when a download finishes (Bikram, 2026-11-27).
 * While Marquee is on screen, movielib's queue is read once a minute. A film that leaves the queue and now
 * has a file is announced. Any download counts, wherever it was started. Nothing runs while Marquee is in
 * the background.
 */
object DoneWatch : Application.ActivityLifecycleCallbacks {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var started = 0
    private var app: Application? = null
    /** movielib movie id → film title, as last seen in the queue */
    private var watching: Map<Int, String> = emptyMap()

    fun init(a: Application) { app = a; a.registerActivityLifecycleCallbacks(this) }

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) job = scope.launch {
            while (isActive) {
                if (movielib.enabled) check()
                delay(60_000)
            }
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (--started <= 0) { started = 0; job?.cancel(); job = null }
    }

    private suspend fun check() {
        val now = try { movielib.queuedTitles() } catch (_: Exception) { return }
        for ((id, title) in watching) {
            if (id in now) continue
            val done = try { movielib.hasFile(id) } catch (_: Exception) { false }
            if (done) app?.let { Toast.makeText(it, "✓ $title is ready to watch", Toast.LENGTH_LONG).show() }
        }
        watching = now
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
