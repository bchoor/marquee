package com.notdxbi.dxbi.tv.marquee

import org.json.JSONObject

/**
 * Sources that turned out dead (a takedown, a fake, a link that answers "none playable"), kept by the
 * source's key for a week. A dead source sorts last in the play order and its card carries a red DOWN chip, but
 * it stays pickable by hand: a takedown can be undone, and a source that plays is cleared again.
 */
object DeadSources {
    private const val PREF = "dead_sources"
    private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000
    private var known: MutableMap<String, Long>? = null

    @Synchronized private fun map(): MutableMap<String, Long> {
        known?.let { return it }
        val now = System.currentTimeMillis()
        val loaded = HashMap<String, Long>()
        try {
            val j = JSONObject(Prefs.text(PREF).ifEmpty { "{}" })
            for (k in j.keys()) { val at = j.optLong(k); if (now - at < KEEP_MS) loaded[k] = at }
        } catch (_: Exception) { }
        known = loaded
        return loaded
    }

    @Synchronized fun isDead(key: String): Boolean = map()[key]?.let { System.currentTimeMillis() - it < KEEP_MS } == true

    @Synchronized fun mark(key: String) {
        map()[key] = System.currentTimeMillis()
        save()
    }

    @Synchronized fun clear(key: String) {
        if (map().remove(key) != null) save()
    }

    /** Debug test hook (HomeActivity "testReset"): forget every dead source */
    @Synchronized fun reset() { known = HashMap(); save() }

    private fun save() {
        val j = JSONObject()
        for ((k, at) in map()) j.put(k, at)
        Prefs.setText(PREF, j.toString())
    }

    /** How a source is named in a Toast: "4K DV · GLHF" (resolution and picture, then its release group, else its add-on) */
    fun label(s: Source): String {
        val picture = listOf(s.resLabel.takeIf { it != "?" }.orEmpty(), s.pictureLabel.takeIf { it != "SDR" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
        return listOf(picture, s.group.ifEmpty { TitleActivity.short(s.addon.name) }).filter { it.isNotEmpty() }.joinToString(" · ")
    }
}
