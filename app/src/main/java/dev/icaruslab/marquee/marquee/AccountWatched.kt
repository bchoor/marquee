package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * Watched marks in the profile's own account: Nuvio's watched items, or the Stremio library's watched state
 * (a film's flags, a show's bit per episode). Trakt has its own queue ([Trakt]); neither waits for the other.
 * A change stays in [Store] until the account takes it or refuses it for good.
 */
object AccountWatched {
    private const val TAG = "MarqueeWatched"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sending = Mutex()

    /** [videos] (the film's id, or episode ids "tt…:season:episode") watched or not. [byHand]: their paused spots go too */
    fun mark(item: Item, videos: List<String>, on: Boolean, byHand: Boolean) {
        if (videos.isEmpty() || Extensions.ownsId(item.id)) return
        val account = account() ?: return
        Store.queueAdd(JSONObject().put("account", account).put("profile", Extensions.profile).put("id", item.id)
            .put("type", item.type).put("name", item.name).put("poster", item.poster).put("videos", JSONArray(videos))
            .put("on", on).put("byHand", byHand).put("at", System.currentTimeMillis()))
        retry()
    }

    /** The current profile's own account: "nuvio", "stremio" or none */
    private fun account() = when {
        Nuvio.signedIn && !Extensions.isStremio(Extensions.profile) -> "nuvio"
        Api.authKey != null -> "stremio"
        else -> null
    }

    /** Sends what is waiting, off the caller's way */
    fun retry() { scope.launch { flush() } }

    /** A Stremio library is reached with the current profile's key, so another profile's change waits for its turn */
    private fun ready(job: JSONObject) = job.has("account") &&
        (job.optString("account") == "nuvio" || job.optString("profile") == Extensions.profile)

    /** Sends what is waiting, oldest first; stops at the first that fails for now */
    private suspend fun flush() = sending.withLock {
        while (true) {
            val (n, job) = Store.queueFirst(::ready) ?: return@withLock
            val account = job.optString("account")
            try {
                if (account == "nuvio") { if (Nuvio.signedIn) Nuvio.setWatched(job) } else if (Api.authKey != null) stremio(job)
                Timber.tag(TAG).i("$account: ${job.optString("id")} ${if (job.optBoolean("on")) "watched" else "unwatched"}, ${job.getJSONArray("videos").length()} video(s)")
            } catch (err: Exception) {
                val code = (err as? ApiError)?.code ?: 0
                if (code !in 400..499 || code == 401 || code == 408 || code == 429) { LogFile.failed("AccountWatched.flush", err); return@withLock } // why: stays queued and goes on the next run
                Timber.tag(TAG).w("$account refused ${job.optString("id")} ($code): ${err.message}")
            }
            Store.queueDone(n)
        }
    }

    // ---- Reading the account's marks back (made in another app, or on another TV) ----
    private val reading = Mutex()
    private var lastRead = 0L
    private var lastProfile = ""
    /** A screen coming back asks often; the account is read at most this often */
    private const val READ_EVERY_MS = 60_000L

    /**
     * Reads the profile's watched marks from its account into [WatchState]; true when any title changed. Nothing is
     * sent back. [library]: the Stremio library's [marks] when the caller has just read it.
     */
    suspend fun read(library: List<Entry>? = null): Boolean = withContext(Dispatchers.IO) {
        reading.withLock {
            val account = account() ?: return@withLock false
            val profile = Extensions.profile
            val now = android.os.SystemClock.elapsedRealtime()
            if (library == null && profile == lastProfile && now - lastRead < READ_EVERY_MS) return@withLock false
            flush() // why: what is waiting goes first, so the read isn't behind this TV
            try {
                val changed = if (account == "nuvio") take(profile, "nuvio:${Nuvio.email}", Nuvio.watched(profile), true)
                    else readStremio(profile, library ?: marks(Api.library()))
                lastRead = now; lastProfile = profile
                changed
            } catch (err: Exception) { LogFile.failed("AccountWatched.read", err); false } // why: no answer leaves the marks as they were
        }
    }

    /** What a Stremio library entry says about watching, taken off the entry before the screens get it */
    class Entry(val id: String, val movie: Boolean, val flagged: Boolean, val field: String)

    fun marks(library: List<JSONObject>): List<Entry> = library.mapNotNull { e ->
        val id = e.optString("_id").takeIf { it.startsWith("tt") } ?: return@mapNotNull null
        // why: the account's own format is turned into the model here, before any screen sees it
        val state = e.optJSONObject("state") ?: return@mapNotNull null
        Entry(id, e.optString("type") == "movie", state.optInt("flaggedWatched") > 0 || state.optInt("timesWatched") > 0,
            state.optString("watched").takeIf { it != "null" }.orEmpty())
    }

    private fun take(profile: String, who: String, watched: Set<String>, complete: Boolean): Boolean {
        // another profile was picked meanwhile: its key may have answered, so this is nobody's list
        if (profile != Extensions.profile) return false
        val (gained, lost) = WatchState.read(profile, "account", who, watched, complete)
        if (gained.isEmpty() && lost.isEmpty()) return false
        Timber.tag(TAG).i("read: ${gained.size} watched, ${lost.size} unwatched")
        Trakt.thumbsChanged((gained + lost).mapTo(HashSet()) { it.substringBefore(':') }) // the posters' ticks
        return true
    }

    /**
     * Films by their flags; a show by its bit per episode, which needs its episode list. A show is worked out again
     * only when its bits changed ("fields" keeps what was read), a few at a time.
     */
    private suspend fun readStremio(profile: String, library: List<Entry>): Boolean {
        // an empty answer says nothing about what was unmarked
        if (library.isEmpty()) return false
        val who = "stremio:${Api.authKey.hashCode()}"
        val before = Store.marks(profile, "account").groupBy { it.substringBefore(':') }
        // another sign-in's shows are all worked out afresh
        if (Store.marks(profile, "account-who") != setOf(who)) Store.setMarks(profile, "fields", emptySet())
        val read = Store.marks(profile, "fields")
        val watched = HashSet<String>()
        val fields = HashSet<String>()
        val shows = mutableListOf<Pair<String, String>>()
        for (e in library) {
            val id = e.id
            if (e.movie) { if (e.flagged) watched += id; continue }
            val field = e.field
            if (field.isEmpty()) continue
            if ("$id $field" in read) { watched += before[id].orEmpty(); fields += "$id $field" } else shows += id to field
        }
        // why: a loop's own result, not the state of a flow
        var changed = false
        shows.chunked(3).forEachIndexed { n, some ->
            coroutineScope {
                some.map { (id, field) -> async {
                    val videos = Session.meta("series", id)?.let { StremioWatched.watched(field, StremioWatched.order(it)) }
                    // only ids of this show: what was read before is found again by its id
                    Triple(id, field, videos?.filter { it.startsWith("$id:") })
                } }.awaitAll()
            }.forEach { (id, field, videos) ->
                // no details or bits that don't fit: what was read before stands, and it is tried again
                if (videos == null) watched += before[id].orEmpty() else { watched += videos; fields += "$id $field" }
            }
            // a long history shows up as it is worked out
            if (n % 10 == 9) changed = take(profile, who, HashSet(watched), false) || changed
        }
        changed = take(profile, who, watched, true) || changed
        if (profile == Extensions.profile) Store.setMarks(profile, "fields", fields)
        return changed
    }

    private suspend fun stremio(job: JSONObject) {
        val id = job.getString("id")
        val on = job.getBoolean("on")
        val item = Item(id, job.optString("type"), job.optString("name"), job.optString("poster"), "", "", "")
        // the newest copy held, else the account's: the put writes the whole entry
        // the library map belongs to the main thread
        val held = withContext(Dispatchers.Main) { Play.library[id] } ?: Api.libraryEntry(id)
        if (held == null && !on) return
        val entry = Api.libraryItem(held, item)
        if (held == null) entry.put("removed", true)
        val state = entry.getJSONObject("state")
        if (item.type == "movie") {
            state.put("flaggedWatched", if (on) 1 else 0).put("timesWatched", if (on) maxOf(1, state.optInt("timesWatched")) else 0)
            if (on) state.put("timeOffset", 0)
        } else {
            val meta = Session.meta(item.type, id) ?: throw java.io.IOException("no details for $id yet")
            val videos = job.getJSONArray("videos").let { a -> (0 until a.length()).map { a.getString(it) } }
            val field = StremioWatched.set(state.optString("watched").takeIf { it != "null" }.orEmpty(), StremioWatched.order(meta), videos, on)
            if (field == null) { Timber.tag(TAG).w("stremio: $id's watched list doesn't match its episodes, left as it is"); return }
            state.put("watched", field)
        }
        if (on) state.put("lastWatched", Api.now())
        entry.put("_mtime", Api.now())
        withContext(Dispatchers.Main) { Play.library[id] = entry }
        Api.libraryPut(entry)
    }
}
