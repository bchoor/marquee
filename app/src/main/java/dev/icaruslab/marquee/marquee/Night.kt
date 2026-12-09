package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.util.WeakHashMap

/**
 * Night dimmer (Bikram, 2026-12-06): one black film over every screen of the app, the player included.
 * Settings → App has the switch ([ON]) and the strength ([STEP], 1 to 8 tenths of black; 5 = 50% on first use).
 * The film is a plain view on top of each activity's window: it never takes focus or clicks, and changing
 * the strength only changes its alpha, so no list or card redraws.
 */
object Night : Application.ActivityLifecycleCallbacks {
    const val ON = "night_on"
    const val STEP = "night_step"
    const val STEP_DEFAULT = 5
    const val STEPS = 8

    /** Each live activity and its film */
    private val films = WeakHashMap<Activity, View>()

    fun init(a: Application) = a.registerActivityLifecycleCallbacks(this)

    /** How black the film is now: 0 (off) to 0.8 */
    val level: Float get() = if (Prefs.on(ON, false)) step() / 10f else 0f

    fun step(): Int = Prefs.choice(STEP, STEP_DEFAULT).coerceIn(1, STEPS)

    /** Paints every open screen with the saved switch and strength */
    fun refresh() = films.values.forEach { it.alpha = level; it.visibility = if (level > 0f) View.VISIBLE else View.GONE }

    override fun onActivityStarted(activity: Activity) {
        val decor = activity.window.decorView as? ViewGroup ?: return
        val film = films.getOrPut(activity) {
            View(activity).apply {
                setBackgroundColor(Color.BLACK)
                isFocusable = false
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        if (film.parent !== decor) {
            (film.parent as? ViewGroup)?.removeView(film)
            decor.addView(film, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        film.alpha = level
        film.visibility = if (level > 0f) View.VISIBLE else View.GONE
    }

    override fun onActivityDestroyed(activity: Activity) { films.remove(activity) }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
}
