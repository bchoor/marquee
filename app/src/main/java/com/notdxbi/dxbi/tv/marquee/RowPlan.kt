package com.notdxbi.dxbi.tv.marquee

import org.json.JSONArray
import org.json.JSONObject

/**
 * Each browse page's rows as it last showed them (name, card shape, how many cards), kept on the TV so the
 * next opening draws them at once, in their final order, as placeholder cards that fill in where they stand
 * (Bikram, 2026-11-30: rows popping in above others made the remote jump).
 */
object RowPlan {
    /** A placeholder card's type: no title behind it yet */
    const val TYPE = "placeholder"

    class Planned(val title: String, val wide: Boolean, val kind: String, val cards: Int)

    fun read(page: String): List<Planned> = try {
        JSONArray(Prefs.text("row_plan_$page").ifEmpty { "[]" }).objects().map {
            Planned(it.optString("t"), it.optBoolean("w"), it.optString("k"), it.optInt("n", 6))
        }.filter { it.title.isNotEmpty() }
    } catch (_: Exception) { emptyList() }

    fun write(page: String, rows: List<Row>) {
        val a = JSONArray()
        for (r in rows) a.put(JSONObject().put("t", r.title).put("w", r.wide).put("k", r.kind).put("n", r.items.size.coerceIn(1, 8)))
        Prefs.setText("row_plan_$page", a.toString())
    }

    /** A row of placeholder cards in the shape the row had last time */
    fun placeholder(p: Planned) = Row(p.title, (0 until p.cards).map { Item("\u0000slot$it", TYPE, "", "", "", "", "") }, p.wide, p.kind)
}
