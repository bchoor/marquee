package com.notdxbi.dxbi.tv.marquee

import android.app.Activity
import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup

/**
 * Menus follow the room: the TV's light sensor (the Bravia has one apps can read) dims Marquee's own
 * screens in a dark room and leaves them full brightness in daylight. Films and trailers are never dimmed.
 * With no sensor, it goes by the clock: dimmer from 9 PM to 7 AM. Settings > Account & app > Dim menus in a dark room.
 */
object RoomLight : Application.ActivityLifecycleCallbacks, SensorEventListener {
    private const val TAG = "room_light_shade"
    private var sensors: SensorManager? = null
    private var light: Sensor? = null
    private var current: Activity? = null
    /** Smoothed room light, in lux; -1 until the sensor answers */
    private var lux = -1f

    val on get() = Prefs.on("room_dim", true)

    fun init(app: Application) {
        sensors = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        light = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
        app.registerActivityLifecycleCallbacks(this)
    }

    /** How dark to make the menus: none in a lit room, up to 45% in the dark */
    private fun shade(): Float {
        if (!on) return 0f
        if (light == null || lux < 0) {
            val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            return if (h >= 21 || h < 7) 0.3f else 0f
        }
        return when {
            lux < 3 -> 0.45f
            lux < 15 -> 0.35f
            lux < 60 -> 0.2f
            lux < 150 -> 0.1f
            else -> 0f
        }
    }

    private fun dims(a: Activity) = a.javaClass.name.startsWith("com.notdxbi.dxbi.tv.marquee.") && a !is TrailerActivity

    private fun paint(a: Activity, animate: Boolean) {
        val root = a.window?.decorView as? ViewGroup ?: return
        var v = root.findViewWithTag<View>(TAG)
        if (v == null) {
            v = View(a).apply { tag = TAG; setBackgroundColor(0xFF000000.toInt()); alpha = 0f; isClickable = false; isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            root.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        v.bringToFront()
        val to = shade()
        if (animate) v.animate().alpha(to).setDuration(1500).start() else v.alpha = to
    }

    override fun onActivityResumed(a: Activity) {
        if (!dims(a)) return
        current = a
        light?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        paint(a, animate = false)
    }

    override fun onActivityPaused(a: Activity) {
        if (current === a) { current = null; sensors?.unregisterListener(this) }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values.firstOrNull() ?: return
        // smoothed so a passing shadow or a bright scene on another screen doesn't flicker the menus
        lux = if (lux < 0) v else lux * 0.8f + v * 0.2f
        current?.let { paint(it, animate = true) }
    }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) = Unit
    override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
    override fun onActivityStarted(a: Activity) = Unit
    override fun onActivityStopped(a: Activity) = Unit
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
    override fun onActivityDestroyed(a: Activity) = Unit
}
