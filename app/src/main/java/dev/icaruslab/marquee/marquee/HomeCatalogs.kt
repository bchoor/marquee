package dev.icaruslab.marquee.marquee

import org.json.JSONArray
import org.json.JSONObject

/**
 * The add-on catalogs shown as rows on Home, Movies and Shows, and their row titles: every catalog an add-on offers
 * for its feed (none that needs a search or another required extra), in the add-ons' order, as other add-on players
 * place them; each genre row (Top game shows) right after the first catalog whose genres offer it.
 *
 * Settings → Home → Catalog rows turns each one off or moves it (kept per profile, as the add-on order is); a
 * catalog the profile never moved keeps its add-on's place.
 */
object HomeCatalogs {
    /** Rows of one genre, asked from the first show catalog that offers it, by the genre's name in the add-on's list */
    private val GENRE_ROWS = listOf("Game-Show" to "Top game shows")
    /** The most catalogs loaded: far more rows than anyone scrolls */
    const val MAX = 40
    /** Kept per profile (PrefsSync): {"order": [key...], "off": [key...]} */
    const val PREF = "home_rows"

    /** A catalog's own key: its add-on, type, id and the extra it is asked with */
    fun key(c: Catalog) = listOf(c.addon.id, c.type, c.id, c.extra).joinToString("|")

    /** Every catalog of these add-ons that may be a row, in the profile's order, turned-off ones included */
    fun all(addons: List<Addon>): List<Catalog> {
        val feeds = addons.filter { Prefs.catalogsOn(it.id) && !Extensions.owns(it) && !Sports.owns(it) && !Sports.live(it) }.flatMap { it.homeCatalogs() }
            .filter { it.type == "movie" || it.type == "series" || it.type == "anime" }
        val genreFrom = GENRE_ROWS.mapNotNull { (genre, title) -> feeds.firstOrNull { it.type == "series" && genre in it.genres }?.let { it to it.genre(genre, title) } }
        val natural = feeds.flatMap { c -> listOf(c) + genreFrom.filter { it.first === c }.map { it.second } }
        val order = saved().optJSONArray("order").strings()
        // the moved ones in their saved order; a catalog never moved (or new) goes after the one before it in the add-ons' order
        val out = natural.filter { key(it) in order }.sortedBy { order.indexOf(key(it)) }.toMutableList()
        natural.forEachIndexed { i, c ->
            if (c in out) return@forEachIndexed
            val prev = natural.subList(0, i).lastOrNull { it in out }
            out.add(if (prev == null) 0 else out.indexOf(prev) + 1, c)
        }
        return out
    }

    /** The catalogs that load, in order */
    fun shown(addons: List<Addon>): List<Catalog> = all(addons).filter { on(it) }.take(MAX)

    fun on(c: Catalog) = key(c) !in saved().optJSONArray("off").strings()

    fun setOn(c: Catalog, on: Boolean) {
        val off = saved().optJSONArray("off").strings().toMutableSet().apply { if (on) remove(key(c)) else add(key(c)) }
        save(saved().put("off", JSONArray(off.toList())))
    }

    /** Moves [c] one place up ([by] -1) or down (+1) among [list] (what Settings shows), and keeps the whole order */
    fun move(list: List<Catalog>, c: Catalog, by: Int) {
        val order = list.toMutableList()
        val at = order.indexOf(c)
        val to = at + by
        if (at < 0 || to !in order.indices) return
        order.add(to, order.removeAt(at))
        save(saved().put("order", JSONArray(order.map { key(it) })))
    }

    /** Back to the add-ons' own order, every row on */
    fun reset() = save(JSONObject())

    /** Whether the profile changed the rows at all (Settings offers the reset only then) */
    fun changed() = saved().let { it.optJSONArray("order").strings().isNotEmpty() || it.optJSONArray("off").strings().isNotEmpty() }

    private fun saved(): JSONObject = try { JSONObject(Prefs.text(PREF).ifEmpty { "{}" }) } catch (err: Exception) { LogFile.failed("HomeCatalogs.saved", err); JSONObject() } // why: an unreadable value reads as the default
    private fun save(o: JSONObject) = Prefs.setText(PREF, o.toString())

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }

    /** A catalog's row kind: anime (its type, or an anime add-on's), else its type */
    fun kindOf(c: Catalog) = if (c.type == "anime" || c.addon.name.contains("anime", ignoreCase = true)) HomeActivity.ANIME else c.type

    /** "Popular · Movies", "Top · Shows": a row says whether it holds films or shows (a genre row names itself) */
    private fun baseTitle(c: Catalog) = if (c.extra.isNotEmpty()) c.name else "${c.name} · ${if (kindOf(c) == HomeActivity.ANIME && c.type != "anime") "Anime" else typeName(c.type)}"

    /** Each catalog's row title; a name two catalogs share: the later one carries its add-on's name */
    fun titles(list: List<Catalog>): List<String> = list.mapIndexed { i, c ->
        baseTitle(c).let { t -> if (list.take(i).any { baseTitle(it) == t }) "$t · ${c.addon.name}" else t }
    }
}
