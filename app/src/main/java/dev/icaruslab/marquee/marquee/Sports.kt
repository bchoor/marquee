package dev.icaruslab.marquee.marquee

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
 * The Sports page. Panel 1 has three sections, one open at
 * a time: LIVE and UPCOMING (today and tomorrow) list the sports found in the Nuvio Live Sports add-on's own events,
 * each with its count (a sport with no games is not listed); RERUNS lists the catalogs SerioussportSync serves, in its
 * order. Panel 2 shows the line under the remote: a sport's games, or a folder's events in headed grids (UFC by year,
 * F1 by season, Premier League and NFL by week, others by month). Which leagues show is managed in SerioussportSync
 *. Neither add-on's catalogs show on Home, Shows or
 * Movies. Everything here is fetched and grouped off the main thread.
 */
object Sports {
    /** SerioussportSync's manifest id (its config.js addonId) */
    const val ADDON_ID = "community.serioussportsync"
    /** Nuvio Live Sports' manifest id (its src/manifest.js) */
    const val LIVE_ADDON_ID = "community.nuvio.live-sports"
    private const val LIVE_CATALOG = "nuvio_sports_live"
    private const val UPCOMING_CATALOG = "nuvio_sports_upcoming"
    /** A live event with no sport given */
    private const val OTHER = "Other"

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
    @Volatile private var loadedAt = 0L
    /** Whether the past events are over 10 min old, so opening the page reads SerioussportSync again */
    fun stale() = System.currentTimeMillis() - loadedAt > freshSecs() * 1000L

    /** 10 min; debug builds can shorten it (debug.marquee.sportsfresh, seconds) for tools/screens/tests/sports-fresh.sh */
    fun freshSecs(): Int = debugProp("sportsfresh").toIntOrNull() ?: (FRESH_MS / 1000).toInt()

    /** Whether the account has SerioussportSync (null: not loaded yet) */
    @Volatile var present: Boolean? = null
        private set

    fun owns(a: Addon) = a.id == ADDON_ID

    /** SerioussportSync's id prefixes ("f1", "ufc"), from its manifest, kept on this TV so a replay is known before the add-ons load */
    private const val PREFIXES_KEY = "sss_id_prefixes"

    /** A SerioussportSync replay: its page is the sports one, with its own Download (an extension that takes events) */
    fun isReplay(item: Item): Boolean {
        if (item.id.startsWith("tt")) return false
        val p = item.id.substringBefore(':', "")
        return p.isNotEmpty() && p in Prefs.set(PREFIXES_KEY)
    }

    private fun keepPrefixes(a: Addon) {
        val m = a.manifest
        val all = (m.optJSONArray("idPrefixes").strings() + m.optJSONArray("resources").objects().flatMap { it.optJSONArray("idPrefixes").strings() })
            .map { it.trim().removeSuffix(":") }.filter { it.isNotEmpty() }.toSet()
        if (all.isNotEmpty() && all != Prefs.set(PREFIXES_KEY)) Prefs.setSetQuiet(PREFIXES_KEY, all)
    }
    /** The live add-on: its catalogs are for this page only */
    fun live(a: Addon) = a.id == LIVE_ADDON_ID

    /** The live add-on's events on now, and those starting today or tomorrow (empty until [loadLive]) */
    @Volatile private var liveNow: List<LiveEvent> = emptyList()
    @Volatile private var upcoming: List<LiveEvent> = emptyList()
    @Volatile private var liveAt = 0L
    /** The live add-on, from the last [loadLive] (SportsLive asks it for a game's sources) */
    @Volatile var liveAddon: Addon? = null
        private set
    /** The games on now and their sport, as Sports shows them (SportsLive's channels) */
    fun liveGames(): List<Pair<Item, String>> = liveNow.map { it.item to it.sport }
    /** A game on now (it plays full screen like a Live TV channel); an upcoming one still opens its page */
    fun isLiveGame(item: Item) = isGame(item) && liveNow.any { it.item.id == item.id }
    /** Whether the live events are over [LIVE_FRESH_MS] old, so opening the page reads them again */
    fun liveStale() = System.currentTimeMillis() - liveAt > (debugProp("sportsfresh").toIntOrNull()?.times(1000L) ?: LIVE_FRESH_MS)

    /** A catalog id no folder should show: upcoming events and the F1/MotoGP side sessions */
    private fun skipped(id: String) = listOf("upcoming", "qualifying", "sprint", "practice").any { id.contains(it) }

    /** Reads every past catalog of SerioussportSync in [addons], a few pages each, all at once */
    suspend fun load(addons: List<Addon>) = offMain {
        val addon = addons.firstOrNull(::owns)
        present = addon != null || addons.any(::live)
        if (addon == null) { events = emptyMap(); folders = emptyList(); return@offMain }
        keepPrefixes(addon)
        Api.shortLived = setOf(addon.base + "/")
        val today = LocalDate.now()
        val catalogs = addon.homeCatalogs().filterNot { skipped(it.id) }
        val got = coroutineScope {
            catalogs.map { c -> async { c.id to catalog(c, today) } }.awaitAll()
        }
        folders = catalogs.map(::folderFor)
        loadedAt = System.currentTimeMillis()
        events = got.groupBy({ it.first }, { it.second }).mapValues { (_, lists) ->
            lists.flatten().distinctBy { it.item.id }.sortedByDescending { it.day }
        }
    }

    /** A live event: its card, and its start (null for one already on) */
    private class LiveEvent(val item: Item, val start: Instant?, val sport: String)

    /** Reads the live add-on's Live now and Upcoming catalogs; Upcoming keeps what starts from now to the end of tomorrow here */
    suspend fun loadLive(addons: List<Addon>) = offMain {
        val addon = addons.firstOrNull(::live)
        liveAddon = addon
        if (addon == null) { liveNow = emptyList(); upcoming = emptyList(); return@offMain }
        Api.liveBases = setOf(addon.base + "/")
        val (now, next) = coroutineScope {
            val a = async { liveCatalog(addon, LIVE_CATALOG) }
            val b = async { liveCatalog(addon, UPCOMING_CATALOG) }
            a.await() to b.await()
        }
        val zone = ZoneId.systemDefault()
        val nowAt = Instant.now()
        val end = LocalDate.now(zone).plusDays(2).atStartOfDay(zone).toInstant()
        if (now != null) liveNow = now.map { LiveEvent(it.item.copy(year = "● LIVE  ·  ${it.sport}"), it.start, it.sport) }
        if (next != null) upcoming = next.filter { val t = it.start; t != null && t.isAfter(nowAt) && t.isBefore(end) }
            .sortedBy { it.start }
            .map { LiveEvent(it.item.copy(year = TIME.format(it.start!!.atZone(zone)) + "  ·  " + it.sport), it.start, it.sport) }
        if (now != null || next != null) liveAt = System.currentTimeMillis()
    }

    /** One live catalog's events, every page (Stremio's skip, 100 a page) up to [LIVE_MAX] (no 24/7 channels), or null when its first page didn't answer */
    private suspend fun liveCatalog(addon: Addon, id: String): List<LiveEvent>? {
        val out = mutableListOf<LiveEvent>()
        var read = 0
        while (read < LIVE_MAX) {
            val extra = if (read == 0) "" else "skip=$read"
            val page = withTimeoutOrNull(20_000) {
                try { Api.read(addon.url("catalog", "tv", id, extra)) { j -> j.optJSONArray("metas").objects() } } catch (err: Exception) { LogFile.failed("Sports.liveCatalog", err); null } // why: an unreadable value reads as the default
            } ?: if (read == 0) return null else break
            if (page.isEmpty()) break
            read += page.size
            out += page.filter { it.optString("releaseInfo") != "24/7" }.map { m ->
                val item = Item.from(m)
                val start = try { Instant.parse(m.optString("released")) } catch (err: Exception) { LogFile.failed("Sports.liveCatalog", err); null } // why: an unreadable value reads as the default
                val sport = m.optJSONArray("genres")?.optString(0).orEmpty().trim().lowercase().split(' ')
                    .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }.ifEmpty { OTHER }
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
                try { Api.read(c.addon.url("catalog", c.type, c.id, extra)) { j -> j.optJSONArray("metas").objects().map(Item::from) } } catch (err: Exception) { LogFile.failed("Sports.catalog", err); null } // why: an unreadable value reads as the default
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

    private fun dayOf(s: String): LocalDate? = try { LocalDate.parse(s.take(10)) } catch (err: Exception) { LogFile.failed("Sports.dayOf", err); null } // why: an unreadable value reads as the default

    private val SHORT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)

    /** The card: the event's own picture, its day under its name */
    private fun card(m: Item, type: String, day: LocalDate) =
        m.copy(type = m.type.ifEmpty { type }, year = day.format(SHORT), background = m.background.ifEmpty { m.poster })

    /** Panel 1's sections */
    enum class Section(val title: String) { FOLLOWING("FOLLOWING"), LIVE("LIVE"), UPCOMING("UPCOMING"), RERUNS("RERUNS") }

    // ---- Following: games picked with long OK, kept on this TV only (never My List) ----
    private const val FOLLOWING_KEY = "sports_following"
    /** A game of the live add-on (live or upcoming): the ones that can be followed */
    fun isGame(item: Item) = item.id.startsWith("nuvio_sport_")
    fun following(id: String) = id in Prefs.set(FOLLOWING_KEY)
    fun setFollowing(id: String, on: Boolean) = Prefs.setSetQuiet(FOLLOWING_KEY, Prefs.set(FOLLOWING_KEY).let { if (on) it + id else it - id })

    /** The followed games still in the add-on's lists: live ones first, then upcoming by start (the same id moves from one to the other) */
    private fun followed(): List<LiveEvent> = followedLive() + followedUpcoming()
    private fun followedLive(): List<LiveEvent> = Prefs.set(FOLLOWING_KEY).let { ids -> if (ids.isEmpty()) emptyList() else liveNow.filter { it.item.id in ids } }
    private fun followedUpcoming(): List<LiveEvent> = Prefs.set(FOLLOWING_KEY).let { ids ->
        if (ids.isEmpty()) emptyList() else upcoming.filter { it.item.id in ids && liveNow.none { l -> l.item.id == it.item.id } }.sortedBy { it.start }
    }
    private const val FOLLOW_LIVE = "following_live"
    private const val FOLLOW_UPCOMING = "following_upcoming"

    /** A line of panel 1 under a section: a sport (its name is its key) or a SerioussportSync folder, and its count */
    data class Entry(val section: Section, val key: String, val name: String, val count: Int)

    /** A section's lines: the sports in the live add-on's own events (only those with games, most games first), or SerioussportSync's folders */
    fun entries(s: Section): List<Entry> = when (s) {
        // two lines, like LIVE and UPCOMING: each opens a grid of just those followed games
        Section.FOLLOWING -> listOfNotNull(
            followedLive().size.takeIf { it > 0 }?.let { Entry(s, FOLLOW_LIVE, "Live", it) },
            followedUpcoming().size.takeIf { it > 0 }?.let { Entry(s, FOLLOW_UPCOMING, "Upcoming", it) })
        Section.LIVE -> bySport(s, liveNow)
        Section.UPCOMING -> bySport(s, upcoming)
        Section.RERUNS -> if (present != true) emptyList() else folders.map { Entry(s, it.key, it.name, events[it.key].orEmpty().size) }
    }

    /** A game card of the Modern Sports page: [kind] is its tab, [start] its start (live and upcoming), [day] a replay's day */
    data class Game(val item: Item, val sport: String, val kind: Section, val start: Instant?, val day: String)

    /** The games under a line of panel 1, newest or soonest first as each tab keeps them */
    fun games(e: Entry): List<Game> = when (e.section) {
        Section.LIVE -> liveNow.filter { it.sport == e.key }.map { Game(it.item, it.sport, e.section, it.start, "") }
        Section.UPCOMING -> upcoming.filter { it.sport == e.key }.map { Game(it.item, it.sport, e.section, it.start, "") }
        Section.RERUNS -> events[e.key].orEmpty().map { Game(it.item, e.name, e.section, null, it.day.format(SHORT)) }
        Section.FOLLOWING -> emptyList()
    }

    /** All of a section's games (for its header's count) */
    fun total(s: Section): Int = when (s) {
        Section.FOLLOWING -> followed().size
        Section.LIVE -> liveNow.size
        Section.UPCOMING -> upcoming.size
        Section.RERUNS -> entries(s).sumOf { it.count }
    }

    private fun bySport(s: Section, list: List<LiveEvent>) = list.groupingBy { it.sport }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { Entry(s, it.key, it.key, it.value) }

    /** Panel 2 for a line of panel 1: a sport's games (Upcoming split into Today and Tomorrow), or a folder's events by year, season, week or month */
    fun entryRows(e: Entry, cols: Int): List<Row> = when (e.section) {
        Section.FOLLOWING -> if (e.key == FOLLOW_LIVE) followedLive().map { it.item }.let { grid("Following · Live", it, cols, it.size) }
            else byDay("Following", followedUpcoming(), cols)
        Section.LIVE -> liveNow.filter { it.sport == e.key }.map { it.item }.let { grid(e.name, it, cols, it.size) }
        Section.UPCOMING -> byDay(e.name, upcoming.filter { it.sport == e.key }, cols)
        Section.RERUNS -> folderRows(e.key, cols)
    }

    /** Upcoming games in a headed grid per day: Today, Tomorrow */
    private fun byDay(name: String, list: List<LiveEvent>, cols: Int): List<Row> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        return list.groupBy { it.start!!.atZone(zone).toLocalDate() }.toSortedMap().flatMap { (d, es) ->
            val h = if (d == today) "$name · Today" else "$name · Tomorrow"
            grid(h, es.map { it.item }, cols, es.size)
        }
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
    /** How long past events are kept before opening the page reads them again */
    private const val FRESH_MS = 10 * 60_000L
    /** How long the live events are kept before opening the page reads them again */
    private const val LIVE_FRESH_MS = 2 * 60_000L
    /** The live add-on's page size (its catalog.js), and the most live events read per catalog */
    private const val LIVE_PAGE = 100
    private const val LIVE_MAX = 500
}
