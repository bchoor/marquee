package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * Each browse page's rows as it last showed them (name, card shape, how many cards), kept on the TV so the
 * next opening draws them at once, in their final order, as placeholder cards that fill in where they stand
 *.
 */
object RowPlan {
    /** A placeholder card's type: no title behind it yet */
    const val TYPE = "placeholder"

    class Planned(val title: String, val wide: Boolean, val kind: String, val cards: Int)

    /**
     * The page's layout: its fixed top rows always in one order (Continue watching, Live TV, My List, as Settings
     * puts them), then the rest as kept last time. A kept layout never decides the top rows' order or drops one:
     * Live TV stands whenever a channel was watched; Continue watching and My List when they showed last time.
     */
    fun read(page: String): List<Planned> {
        val kept = kept(page)
        if (kept.isEmpty()) return fixed(page)
        val top = fixed(page).filter { f -> f.title == HomeActivity.LIVE_ROW || kept.any { it.title == f.title } }
            .map { f -> kept.firstOrNull { it.title == f.title } ?: f }
        return top + kept.filter { k -> k.title !in TOP_ROWS }
    }
    private val TOP_ROWS = setOf(HomeActivity.CONTINUE, HomeActivity.LIVE_ROW, HomeActivity.MY_LIST_ROW)

    private fun kept(page: String): List<Planned> = try {
        JSONArray(Prefs.text("row_plan_$page").ifEmpty { "[]" }).objects().map {
            Planned(it.optString("t"), it.optBoolean("w"), it.optString("k"), it.optInt("n", 6))
        }.filter { it.title.isNotEmpty() }
    } catch (_: Exception) { emptyList() }

    fun write(page: String, rows: List<Row>) {
        val a = JSONArray()
        for (r in rows) a.put(JSONObject().put("t", r.title).put("w", r.wide).put("k", r.kind).put("n", r.items.size.coerceIn(1, 8)))
        Prefs.setText("row_plan_$page", a.toString())
        if (LogFile.debugLogging) Timber.tag("MarqueePlan").d("kept $page: ${rows.joinToString(";") { it.title }}")
    }

    /**
     * The page's layout before it was ever kept: its fixed top rows (Continue watching, Live TV on Home when a
     * channel was watched, My List), in the order Settings puts them
     */
    fun fixed(page: String): List<Planned> {
        if (page == HomeActivity.ANIME) return emptyList()
        val cw = Planned(HomeActivity.CONTINUE, true, "", 6)
        val live = Planned(HomeActivity.LIVE_ROW, true, Live.TYPE, 6).takeIf { page == HomeActivity.HOME && Store.liveRecent().isNotEmpty() }
        val mine = Planned(HomeActivity.MY_LIST_ROW, false, "", 8)
        return (if (Prefs.continueFirst) listOf(cw, live, mine) else listOf(mine, cw, live)).filterNotNull()
    }

    /** Each page's cards as they last showed, per profile, in their own file (they never go to the server) */
    private lateinit var cards: SharedPreferences
    fun init(ctx: Context) { cards = ctx.getSharedPreferences("row_cards", Context.MODE_PRIVATE) }
    private fun cardsKey(page: String) = "${Extensions.profile}|$page"
    /** The most cards kept per row: what a screen shows and a little more */
    private const val KEPT_CARDS = 12

    /** The rows this profile's page showed last time, with their cards, by title: drawn in place until each row's own answer is in */
    fun keptCards(page: String): Map<String, Row> = read.getOrPut(cardsKey(page)) { readCards(page) }
    /** Read once per page and profile: each render while loading asks again */
    private val read = mutableMapOf<String, Map<String, Row>>()

    private fun readCards(page: String): Map<String, Row> = if (!::cards.isInitialized) emptyMap() else try {
        JSONArray(cards.getString(cardsKey(page), null) ?: "[]").objects().map { r ->
            Row(r.optString("t"), r.optJSONArray("i").objects().map { o ->
                fun t(k: String) = o.optString(k)
                Item(t("id"), t("type"), t("name"), t("poster"), t("background"), t("description"), t("year"),
                    o.optDouble("progress", 0.0).toFloat(), t("videoId"), t("subtitle"), t("rating"), t("left"), t("episode"))
            }, r.optBoolean("w"), r.optString("k"), r.optBoolean("h", true), r.optInt("c", -1), r.optString("d"))
        }.filter { it.title.isNotEmpty() && it.items.isNotEmpty() }.associateBy { it.title }
    } catch (_: Exception) { emptyMap() }

    fun keepCards(page: String, rows: List<Row>) {
        if (!::cards.isInitialized) return
        val a = JSONArray()
        // a row still all placeholders is not kept: it would come back as cards that never fill
        for (r in rows.filter { r -> r.items.any { it.type != TYPE } }) a.put(JSONObject().put("t", r.title).put("w", r.wide).put("k", r.kind).put("h", r.heading).put("c", if (r.count >= 0) r.count else r.items.size).put("d", r.display)
            .put("i", JSONArray().apply { for (it in r.items.take(KEPT_CARDS)) put(JSONObject().put("id", it.id).put("type", it.type).put("name", it.name)
                .put("poster", it.poster).put("background", it.background).put("description", it.description).put("year", it.year)
                .put("progress", it.progress.toDouble()).put("videoId", it.videoId).put("subtitle", it.subtitle).put("rating", it.rating)
                .put("left", it.left).put("episode", it.episode)) }))
        cards.edit().putString(cardsKey(page), a.toString()).apply()
        read.remove(cardsKey(page))
    }

    /** A row of placeholder cards in the shape the row had last time */
    fun placeholder(p: Planned) = Row(p.title, (0 until p.cards).map { Item("\u0000slot$it", TYPE, "", "", "", "", "") }, p.wide, p.kind)
}
