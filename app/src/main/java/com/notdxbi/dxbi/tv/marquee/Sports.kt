package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * The Sports page (Bikram, 2026-12-03: "two layers"): past events from the SerioussportSync add-on in the account.
 * Page 1 is a grid of folders (UFC, F1, Premier League, NBA, NFL, Tennis, More) and a Latest grid; a folder is
 * a grid split into headed parts (UFC by year, F1 by season, Premier League and NFL by week, NBA by month).
 * Its catalogs never show on Home, Shows or Movies. Everything here is fetched and grouped off the main thread.
 */
object Sports {
    /** SerioussportSync's manifest id (its config.js addonId) */
    const val ADDON_ID = "community.serioussportsync"
    /** A folder card on page 1 (its id is the folder's key) */
    const val FOLDER = "sports-folder"
    const val LATEST = "Latest"
    const val FOLDERS_ROW = "Sports"

    enum class Group { YEAR, SEASON, WEEK, MONTH, NONE }

    /** A folder: its catalogs by id (or, for More, every past catalog no other folder takes) */
    class Folder(val key: String, val name: String, val catalogs: List<String>, val group: Group)

    val FOLDERS = listOf(
        Folder("ufc", "UFC", listOf("ufc-recent"), Group.YEAR),
        Folder("f1", "F1", listOf("f1-race"), Group.SEASON),
        Folder("epl", "Premier League", listOf("epl-recent"), Group.WEEK),
        Folder("nba", "NBA", listOf("nba-recent"), Group.MONTH),
        Folder("nfl", "NFL", listOf("nfl-recent"), Group.WEEK),
        // no built-in tennis catalog: a tennis one added in SerioussportSync (a custom promotion) lands here
        Folder("tennis", "Tennis", emptyList(), Group.MONTH),
        Folder("more", "More", emptyList(), Group.NONE),
    )

    /** One past event and its day */
    private class Event(val item: Item, val day: LocalDate)

    /** Each folder's events, newest first (empty until [load]) */
    @Volatile private var events: Map<String, List<Event>> = emptyMap()
    /** Whether the account has SerioussportSync (null: not loaded yet) */
    @Volatile var present: Boolean? = null
        private set

    fun owns(a: Addon) = a.id == ADDON_ID

    /** A catalog id no folder should show: upcoming events and the F1/MotoGP side sessions */
    private fun skipped(id: String) = listOf("upcoming", "qualifying", "sprint", "practice").any { id.contains(it) }

    private fun folderOf(catalogId: String): String? {
        FOLDERS.firstOrNull { catalogId in it.catalogs }?.let { return it.key }
        if (catalogId.contains("tennis")) return "tennis"
        if (skipped(catalogId)) return null
        return "more"
    }

    /** Reads every past catalog of SerioussportSync in [addons], a few pages each, all at once */
    suspend fun load(addons: List<Addon>) = offMain {
        val addon = addons.firstOrNull(::owns)
        present = addon != null
        if (addon == null) { events = emptyMap(); return@offMain }
        val today = LocalDate.now()
        val got = coroutineScope {
            addon.homeCatalogs().mapNotNull { c -> folderOf(c.id)?.let { f -> f to c } }.map { (f, c) ->
                async { f to catalog(c, today) }
            }.awaitAll()
        }
        events = got.groupBy({ it.first }, { it.second }).mapValues { (_, lists) ->
            lists.flatten().distinctBy { it.item.id }.sortedByDescending { it.day }
        }
    }

    /** A catalog's past events, page after page (Stremio's skip) until it runs out or [MAX] are in */
    private suspend fun catalog(c: Catalog, today: LocalDate): List<Event> {
        val out = mutableListOf<Event>()
        val seen = HashSet<String>()
        while (out.size < MAX) {
            val extra = if (seen.isEmpty()) "" else "skip=${seen.size}"
            val page = withTimeoutOrNull(20_000) {
                try { Api.read(c.addon.url("catalog", c.type, c.id, extra)) { j -> j.optJSONArray("metas").objects().map(Item::from) } } catch (_: Exception) { null }
            } ?: break
            val fresh = page.filter { it.id.isNotEmpty() && seen.add(it.id) }
            if (fresh.isEmpty()) break
            for (m in fresh) {
                val day = dayOf(m.year) ?: continue
                if (day.isAfter(today)) continue
                out += Event(card(m, c.type, day), day)
            }
        }
        return out
    }

    private fun dayOf(s: String): LocalDate? = try { LocalDate.parse(s.take(10)) } catch (_: Exception) { null }

    private val SHORT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)

    /** The card: the event's own picture, its day under its name */
    private fun card(m: Item, type: String, day: LocalDate) =
        m.copy(type = m.type.ifEmpty { type }, year = day.format(SHORT), background = m.background.ifEmpty { m.poster })

    /** Page 1: the folders, then the newest events of every folder, as grids [cols] wide */
    fun hubRows(cols: Int): List<Row> {
        if (present != true) return emptyList()
        val folders = FOLDERS.map { f ->
            val first = events[f.key].orEmpty().firstOrNull()?.item
            val n = events[f.key].orEmpty().size
            Item(f.key, FOLDER, f.name, first?.background.orEmpty(), first?.background.orEmpty(), "", "",
                subtitle = if (n == 0) "No events yet" else "$n events")
        }
        val latest = events.values.flatten().distinctBy { it.item.id }.sortedByDescending { it.day }.take(cols * LATEST_LINES).map { it.item }
        return grid(FOLDERS_ROW, folders, cols, FOLDERS.size) + grid(LATEST, latest, cols, latest.size)
    }

    /** A folder's page: a headed grid per year, season, week or month, newest first */
    fun folderRows(key: String, cols: Int): List<Row> {
        val f = FOLDERS.firstOrNull { it.key == key } ?: return emptyList()
        val list = events[key].orEmpty()
        val parts: List<Pair<String, List<Item>>> = when (f.group) {
            Group.NONE -> listOf(f.name to list.map { it.item })
            else -> list.groupBy { heading(f.group, it.day) }.map { (h, es) -> h to es.map { it.item } }
        }
        return parts.flatMap { (h, items) -> grid(h, items, cols, items.size) }
    }

    fun name(key: String) = FOLDERS.firstOrNull { it.key == key }?.name.orEmpty()

    /** "2026", "2026 season", "Week of Dec 2" (Tuesday to Monday: a weekend round and its Monday game together), "December 2026" */
    private fun heading(g: Group, d: LocalDate): String = when (g) {
        Group.YEAR -> d.year.toString()
        Group.SEASON -> "${d.year} season"
        Group.WEEK -> "Week of " + d.with(TemporalAdjusters.previousOrSame(DayOfWeek.TUESDAY)).format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US))
        Group.MONTH -> d.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US))
        Group.NONE -> ""
    }

    /** A grid: lines of [cols] wide cards, only the first with the heading and the grid's count */
    private fun grid(title: String, items: List<Item>, cols: Int, count: Int) = items.chunked(cols.coerceAtLeast(1)).mapIndexed { i, line ->
        Row(if (i == 0) title else "$title ${i + 1}", line, wide = true, kind = KIND, heading = i == 0, count = count)
    }

    const val KIND = "sports"
    /** Events read per catalog at most */
    private const val MAX = 400
    /** Lines in page 1's Latest grid */
    private const val LATEST_LINES = 3
}
