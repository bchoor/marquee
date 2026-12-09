package dev.icaruslab.marquee

import android.content.Context

/**
 * The subtitle dimming picked in the player (Subtitles → Appearance) for one film or one episode
 * (Bikram, 2026-12-03); one with no pick follows Settings → Subtitles → Dim on HDR and Dolby Vision.
 */
object SubDimMemory {
    private const val PREFS = "sub-dim-picks"
    private const val KEEP = 500

    fun get(context: Context, key: String): Boolean? {
        if (key.isEmpty()) return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.contains(key)) prefs.getLong(key, 0L) > 0 else null
    }

    /** Kept as the time picked, signed: positive = on, negative = off (only the latest picks stay) */
    fun save(context: Context, key: String, on: Boolean) {
        if (key.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val edit = prefs.edit().putLong(key, if (on) now else -now)
        if (prefs.all.size > KEEP) {
            prefs.all.entries.sortedBy { kotlin.math.abs(it.value as? Long ?: 0L) }
                .take(prefs.all.size - KEEP).forEach { edit.remove(it.key) }
        }
        edit.apply()
    }
}
