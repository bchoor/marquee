package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * The Sports page (Bikram, 2026-12-03: "two layers"): past events from the SerioussportSync add-on in the account.
 * Page 1 is a grid of folders, one per catalog SerioussportSync serves, in its order, and a Latest grid; a folder is a
 * grid split into headed parts (UFC by year, F1 by season, Premier League and NFL by week, others by month). Which
 * leagues show is managed in SerioussportSync (Bikram, 2026-12-05: turn a league off there, never in the app).
 * Above them: Live now and Later today, from the Nuvio Live Sports add-on in the account. Neither add-on's catalogs
 * show on Home, Shows or Movies. Everything here is fetched and grouped off the main thread.
 */
object Sports {
    /** SerioussportSync's manifest id (its config.js addonId) */
    const val ADDON_ID = "community.serioussportsync"
    /** A folder card on page 1 (its id is the folder's key) */
    const val FOLDER = "sports-folder"
    const val LATEST = "Latest"
    /** Nuvio Live Sports' manifest id (its src/manifest.js) */
    const val LIVE_ADDON_ID = "community.nuvio.live-sports"
    const val LIVE_NOW = "Live now"
    const val LATER_TODAY = "Later today"
    private const val LIVE_CATALOG = "nuvio_sports_live"
    private const val UPCOMING_CATALOG = "nuvio_sports_upcoming"
    const val FOLDERS_ROW = "Sports"

    enum class Group { YEAR, SEASON, WEEK, MONTH, NONE }

    /** A folder: one catalog of SerioussportSync (its key is the catalog's id) */
    class Folder(val key: String, val name: String, val group: Group)

    /** The folders, from SerioussportSync's own catalogs (empty until [load]) */
    @Volatile private var folders: List<Folder> = emptyList()

    /** A catalog's folder: its name without "Recent" / "Race" ("UFC Recent" is UFC), parts by its league's rhythm */
    private fun folderFor(c: Catalog) = Folder(c.id, c.name.removeSuffix(" Recent").removeSuffix(" Race").trim().ifEmpty { c.id },
        when {
            c.id.startsWith("ufc") -> Group.YEAR
            c.id.startsWith("f1") -> Group.SEASON
            c.id.startsWith("epl") || c.id.startsWith("nfl") -> Group.WEEK
            else -> Group.MONTH
        })

    /** One past event and its day */
    private class Event(val item: Item, val day: LocalDate)

    /** Each folder's events, newest first (empty until [load]) */
    @Volatile private var events: Map<String, List<Event>> = emptyMap()
    /** Whether the account has SerioussportSync (null: not loaded yet) */
    @Volatile var present: Boolean? = null
        private set

    fun owns(a: Addon) = a.id == ADDON_ID
    /** The live add-on: its catalogs are for this page only */
    fun live(a: Addon) = a.id == LIVE_ADDON_ID

    /** Live now and Later today, as cards (empty until [loadLive]) */
    @Volatile private var liveNow: List<Item> = emptyList()
    @Volatile private var laterToday: List<Item> = emptyList()
    @Volatile private var liveAt = 0L
    /** Whether the live rows are over [LIVE_FRESH_MS] old, so opening the page reads them again */
    fun liveStale() = System.currentTimeMillis() - liveAt > LIVE_FRESH_MS

    /** A catalog id no folder should show: upcoming events and the F1/MotoGP side sessions */
    private fun skipped(id: String) = listOf("upcoming", "qualifying", "sprint", "practice").any { id.contains(it) }

    /** Reads every past catalog of SerioussportSync in [addons], a few pages each, all at once */
    suspend fun load(addons: List<Addon>) = offMain {
        val addon = addons.firstOrNull(::owns)
        present = addon != null || addons.any(::live)
        if (addon == null) { events = emptyMap(); folders = emptyList(); return@offMain }
        val today = LocalDate.now()
        val catalogs = addon.homeCatalogs().filterNot { skipped(it.id) }
        val got = coroutineScope {
            catalogs.map { c -> async { c.id to catalog(c, today) } }.awaitAll()
        }
        folders = catalogs.map(::folderFor)
        events = got.groupBy({ it.first }, { it.second }).mapValues { (_, lists) ->
            lists.flatten().distinctBy { it.item.id }.sortedByDescending { it.day }
        }
    }

    /** A live event: its card, and its start (null for one already on) */
    private class LiveEvent(val item: Item, val start: Instant?, val sport: String)

    /** Reads the live add-on's Live now and Upcoming catalogs; Later today keeps what starts before midnight here */
    suspend fun loadLive(addons: List<Addon>) = offMain {
        val addon = addons.firstOrNull(::live)
        if (addon == null) { liveNow = emptyList(); laterToday = emptyList(); return@offMain }
        val (now, next) = coroutineScope {
            val a = async { liveCatalog(addon, LIVE_CATALOG) }
            val b = async { liveCatalog(addon, UPCOMING_CATALOG) }
            a.await() to b.await()
        }
        val zone = ZoneId.systemDefault()
        val nowAt = Instant.now()
        val midnight = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant()
        if (now != null) liveNow = now.map { it.item.copy(year = "● LIVE  ·  ${it.sport}") }
        if (next != null) laterToday = next.filter { val t = it.start; t != null && t.isAfter(nowAt) && t.isBefore(midnight) }
            .sortedBy { it.start }
            .map { it.item.copy(year = TIME.format(it.start!!.atZone(zone)) + "  ·  " + it.sport) }
        if (now != null || next != null) liveAt = System.currentTimeMillis()
    }

    /** One live catalog's events, every page (Stremio's skip, 100 a page) up to [LIVE_MAX] (no 24/7 channels), or null when its first page didn't answer */
    private suspend fun liveCatalog(addon: Addon, id: String): List<LiveEvent>? {
        val out = mutableListOf<LiveEvent>()
        var read = 0
        while (read < LIVE_MAX) {
            val extra = if (read == 0) "" else "skip=$read"
            val page = withTimeoutOrNull(20_000) {
                try { Api.read(addon.url("catalog", "tv", id, extra)) { j -> j.optJSONArray("metas").objects() } } catch (_: Exception) { null }
            } ?: if (read == 0) return null else break
            if (page.isEmpty()) break
            read += page.size
            out += page.filter { it.optString("releaseInfo") != "24/7" }.map { m ->
                val item = Item.from(m)
                val start = try { Instant.parse(m.optString("released")) } catch (_: Exception) { null }
                val sport = m.optJSONArray("genres")?.optString(0).orEmpty().lowercase().split(' ')
                    .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                LiveEvent(item.copy(type = item.type.ifEmpty { "tv" }, name = liveName(item.name), background = item.background.ifEmpty { item.poster }), start, sport)
            }
            // a page short of a full one is the last
            if (page.size < LIVE_PAGE) break
        }
        return out.distinctBy { it.item.id }
    }

    /** The event's name without the add-on's own marker ("🔴 LIVE: ", "⏱️ ") */
    private fun liveName(s: String) = s.removePrefix("🔴 LIVE: ").removePrefix("⏱️ ").removePrefix("📺 ").trim()

    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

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
        val shelf = folders
        val tiles = shelf.map { f ->
            val first = events[f.key].orEmpty().firstOrNull()?.item
            val n = events[f.key].orEmpty().size
            Item(f.key, FOLDER, f.name, first?.background.orEmpty(), first?.background.orEmpty(), "", "",
                subtitle = if (n == 0) "No events yet" else "$n events")
        }
        val latest = events.values.flatten().distinctBy { it.item.id }.sortedByDescending { it.day }.take(cols * LATEST_LINES).map { it.item }
        val now = liveNow
        val later = laterToday
        return grid(LIVE_NOW, now, cols, now.size) + grid(LATER_TODAY, later, cols, later.size) +
            grid(FOLDERS_ROW, tiles, cols, shelf.size) + grid(LATEST, latest, cols, latest.size)
    }

    /** A folder's page: a headed grid per year, season, week or month, newest first */
    fun folderRows(key: String, cols: Int): List<Row> {
        val f = folders.firstOrNull { it.key == key } ?: return emptyList()
        val list = events[key].orEmpty()
        val parts: List<Pair<String, List<Item>>> = when (f.group) {
            Group.NONE -> listOf(f.name to list.map { it.item })
            else -> list.groupBy { heading(f.group, it.day) }.map { (h, es) -> h to es.map { it.item } }
        }
        return parts.flatMap { (h, items) -> grid(h, items, cols, items.size) }
    }

    fun name(key: String) = folders.firstOrNull { it.key == key }?.name.orEmpty()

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
    /** How long the live rows are kept before opening the page reads them again */
    private const val LIVE_FRESH_MS = 2 * 60_000L
    /** The live add-on's page size (its catalog.js), and the most live events read per catalog */
    private const val LIVE_PAGE = 100
    private const val LIVE_MAX = 500
}
