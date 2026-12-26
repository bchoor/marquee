package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where you are in every film and episode, and what you've watched, shared by every TV.
 *
 * The Stremio library keeps one spot per title (the last episode stopped), so a show's other episodes
 * lost their bars. This keeps one spot per film or episode ("tt…" or "tt…:season:episode"):
 * - on this TV, written about every 90 s while it plays and at once on a pause or a stop (as Nuvio's app does);
 * - on Trakt, for the profile signed in on this TV (start, pause and stop only; Trakt keeps a percent, no cut).
 * Another TV resumes from the profile's account (Stremio library or Nuvio progress, sent on a pause and a stop;
 * the maintainer, 2026-12-04: "let Nuvio track progress for us"). The newest wins.
 *
 * Watched marks come from Trakt, the profile's account ([AccountWatched]) and this TV. The last change seen wins:
 * what a source gains since it was last read is watched, what it loses is not ("off", so a source still holding the
 * old mark can't bring it back). Reading never writes to a source.
 */
object WatchState {
    /** [pct] 0..1; [ms] and [durationMs] are 0 when only Trakt knows it (Trakt keeps a percent) */
    class Spot(val pct: Float, val ms: Long, val durationMs: Long, val at: Long)

    /** Each profile keeps its own spots and marks on this TV, in [Store] (the main profile is "") */
    private val profile get() = Extensions.profile
    /** The episodes marked watched on this TV, for the current profile */
    private val mineWatched get() = Store.marks(profile, "mine")
    /** Debug test hook: [id] counts as marked watched on this TV */
    fun markHere(id: String) = Store.addMark(profile, "mine", id)
    /** Unmarked here or in a source, and not marked again anywhere since */
    private val off get() = Store.marks(profile, "off")
    /** What Trakt and the server said, for the profile it was read for; another profile starts empty */
    private class Seen(val profile: String) {
        @Volatile var remote: Map<String, Spot> = emptyMap()
        /** Trakt's id for each paused spot, so a watched title's spot can be taken off */
        @Volatile var remoteIds: Map<String, Long> = emptyMap()
        /** Trakt's paused titles as Continue watching cards, newest first, with when */
        @Volatile var remoteCards: List<Pair<Item, Long>> = emptyList()
    }
    @Volatile private var seenHolder = Seen("")
    private val seen: Seen get() = seenHolder.let { if (it.profile == Extensions.profile) it else Seen(Extensions.profile).also { n -> seenHolder = n } }
    private var remote: Map<String, Spot>
        get() = seen.remote
        set(v) { seen.remote = v }
    private var remoteIds: Map<String, Long>
        get() = seen.remoteIds
        set(v) { seen.remoteIds = v }
    fun playbackId(id: String) = remoteIds[id]
    /** Trakt's paused titles for Continue watching; none when the profile isn't signed in to Trakt */
    fun traktCards(): List<Pair<Item, Long>> = if (Trakt.signedIn) seen.remoteCards else emptyList()
    /** Kept across restarts, so a mark that is new on Trakt (the other TV finished it) is told apart */
    private val remoteWatched: Set<String> get() = Store.marks(profile, "trakt")
    /** The account's list as last read */
    private val accountWatched: Set<String> get() = Store.marks(profile, "account")

    /** This TV's spots for the current profile, by "id" or "id#CUT" (memory: no disk read) */
    private fun local(): Map<String, Spot> = Store.spots(profile)

    // One spot per cut: Extended, Director's Cut and so on each keep
    // their own spot under "id#CUT"; the plain or Theatrical cut keeps "id". Other files of the same cut share it.
    // Trakt keeps one percent per title with no cut, so its spot stands in only when this TV has none for any cut.

    /** The cut a source's [edition] names, as spots are keyed: "" for a plain or Theatrical release */
    fun cut(edition: String?): String = edition.orEmpty().takeUnless { it == "THEATRICAL" }.orEmpty()
    private fun key(id: String, cut: String) = if (cut.isEmpty()) id else "$id#$cut"
    private fun localCuts(all: Map<String, Spot>, id: String) = all.keys.filter { it == id || it.startsWith("$id#") }

    /** Every cut's spot of [id] on this TV, by key */
    private fun cutSpots(id: String): Map<String, Spot> {
        val all = local()
        return localCuts(all, id).mapNotNull { k -> all[k]?.let { k to it } }.toMap()
    }

    /** The newest spot for [id] in any cut, or null when it isn't part-way (the bars) */
    fun spot(id: String): Spot? {
        val s = (cutSpots(id).values + listOfNotNull(remote[id])).maxByOrNull { it.at } ?: return null
        return s.takeIf { it.pct > 0f }
    }

    /** The spot for [id] in [cut] (resume): that cut's own or Trakt's, whichever is newer; none when another cut was watched last */
    fun spotFor(id: String, cut: String): Spot? {
        val cuts = cutSpots(id)
        val trakt = remote[id]
        val own = cuts[key(id, cut)]
        val s = when {
            own != null -> if (trakt != null && trakt.at > own.at + 10_000) trakt else own
            cuts.isNotEmpty() -> cuts.values.maxOf { it.at }.let { newest -> trakt?.takeIf { it.at > newest + 10_000 } }
            else -> trakt
        }
        return s?.takeIf { it.pct > 0f }
    }

    /** How far into [id], in ms; a Trakt-only spot uses [runtimeMs] (the episode's length) */
    fun ms(id: String, runtimeMs: Long = 0): Long {
        val s = spot(id) ?: return 0
        return if (s.ms > 0) s.ms else (s.pct * runtimeMs).toLong()
    }

    fun watched(id: String) = !unmarked(id) && (id in remoteWatched || id in accountWatched || id in mineWatched)
    /** Overrides an older mark kept elsewhere (a library entry's flags) */
    fun unmarked(id: String) = id in off

    /**
     * A source's watched list as read now ([kind] "trakt" or "account", [who] its sign-in). [complete] false: only part
     * of it could be read, so nothing counts as lost. Another sign-in's list is never compared with this one's.
     * Returns the ids gained and lost since the last read.
     */
    fun read(profile: String, kind: String, who: String, now: Set<String>, complete: Boolean): Pair<Set<String>, Set<String>> {
        val same = Store.marks(profile, "$kind-who") == setOf(who)
        val was = if (same) Store.marks(profile, kind) else emptySet()
        val gained = now - was
        val lost = if (same && complete) was - now else emptySet()
        // the differences are worked out above, off the lock: a mark by hand never waits for a long list
        synchronized(this) {
            if (gained.isNotEmpty() || lost.isNotEmpty()) {
                val gone = Store.marks(profile, "off")
                Store.setMarks(profile, "off", gone - gained + lost)
                if (lost.isNotEmpty()) Store.setMarks(profile, "mine", Store.marks(profile, "mine") - lost)
            }
            Store.setMarks(profile, kind, if (complete) now else was + now)
            Store.setMarks(profile, "$kind-who", setOf(who))
        }
        return gained to lost
    }

    /** The episode of [showId] you stopped in most recently, if any */
    fun latestEpisode(showId: String): Pair<String, Long>? {
        val ids = local().keys.map { it.substringBefore('#') } + remote.keys
        return ids.filter { it.startsWith("$showId:") }.distinct()
            .mapNotNull { id -> spot(id)?.let { id to it.at } }.maxByOrNull { it.second }
    }

    /** The player stopped: keep where (or that it finished), here and on Trakt */
    // synchronized: a closed player keeps its spot on the marquee-close thread while the main thread may keep another
    @Synchronized
    fun stopped(item: Item, videoId: String, ms: Long, durationMs: Long, done: Boolean, report: String? = "stopped", cut: String = "") {
        if (videoId.isEmpty() || durationMs <= 0) return
        // an extension's episode: the extension keeps its own Up next (Trakt has no ids for it)
        if (Extensions.ownsId(videoId) && (done || report == "stopped")) Extensions.progress(videoId, if (done) durationMs else ms, durationMs)
        // one row: this spot written, or the finished one's cuts taken off (Store keeps the newest 400)
        if (done) Store.removeSpots(profile, localCuts(local(), videoId))
        else Store.putSpot(profile, key(videoId, cut), Spot((ms.toDouble() / durationMs).toFloat(), ms, durationMs, System.currentTimeMillis()))
        // the TV home screen's Continue watching row follows the same spot
        if (done) WatchNext.remove(videoId) else WatchNext.progress(item, videoId, ms, durationMs)
        if (done) {
            Store.addMark(profile, "mine", videoId)
            Store.removeMark(profile, "off", videoId)
            remote = remote - videoId
        } else if (report != null) Trakt.playing(item, videoId, ms, durationMs, report)
    }

    /** Marked watched by hand: no bar left */
    @Synchronized
    fun markedWatched(videoId: String) {
        Store.removeSpots(profile, localCuts(local(), videoId))
        remote = remote - videoId
        Store.addMark(profile, "mine", videoId)
        Store.removeMark(profile, "off", videoId)
        WatchNext.remove(videoId)
    }

    /** [key] is this title's own id or one of its episodes ("tt…:1:2") */
    private fun ofTitle(id: String, key: String) = key == id || key.startsWith("$id:")

    /** On Trakt's paused list: the card shows even when the library has no entry for it */
    fun pausedOnTrakt(id: String) = traktCards().any { it.first.id == id }

    /** Removed from Continue watching: every paused spot of the title goes from this TV, Trakt's list and the home screen row */
    @Synchronized
    fun droppedProgress(item: Item, videoId: String) {
        val held = seen
        val keys = (localCuts(local(), videoId) + local().keys.filter { ofTitle(item.id, it.substringBefore('#')) } +
            held.remote.keys.filter { ofTitle(item.id, it) }).toSet()
        Store.removeSpots(profile, keys.toList())
        Trakt.dropPaused(held.remoteIds.filterKeys { ofTitle(item.id, it) }.values)
        held.remote = held.remote.filterKeys { !ofTitle(item.id, it) }
        held.remoteIds = held.remoteIds.filterKeys { !ofTitle(item.id, it) }
        held.remoteCards = held.remoteCards.filter { it.first.id != item.id }
        keys.forEach { WatchNext.remove(it.substringBefore('#')) }
        WatchNext.remove(videoId)
    }

    /** Marked watched by mistake: no longer watched */
    @Synchronized
    fun unmarkedWatched(videoId: String) {
        Store.addMark(profile, "off", videoId)
        Store.removeMark(profile, "mine", videoId)
    }

    /** Reads the profile's watch state from Trakt; true when it changed what a page shows */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        val mine = seen // a profile switch meanwhile must not get this profile's answers
        val p = Trakt.progress() ?: return@withContext false
        val spots = mutableMapOf<String, Spot>()
        p.playback.forEach { (id, pct, at) -> spots.putIfAbsent(id, Spot(pct, 0, 0, at)) }
        val w = p.watched
        // finished elsewhere since we last looked: this TV's bar for it goes
        val fresh = w - remoteWatched
        if (fresh.isNotEmpty()) {
            val all = Store.spots(mine.profile)
            Store.removeSpots(mine.profile, fresh.filter { it !in spots }.flatMap { localCuts(all, it) })
        }
        val moved = spots.mapValues { it.value.pct } != mine.remote.mapValues { it.value.pct }
        mine.remote = spots
        mine.remoteIds = p.playbackIds
        mine.remoteCards = p.cards
        val (gained, lost) = read(mine.profile, "trakt", Trakt.nameOf(mine.profile), w, p.complete)
        moved || gained.isNotEmpty() || lost.isNotEmpty()
    }
}
