package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
        val account = when {
            Nuvio.signedIn && !Extensions.isStremio(Extensions.profile) -> "nuvio"
            Api.authKey != null -> "stremio"
            else -> return
        }
        Store.queueAdd(JSONObject().put("account", account).put("profile", Extensions.profile).put("id", item.id)
            .put("type", item.type).put("name", item.name).put("poster", item.poster).put("videos", JSONArray(videos))
            .put("on", on).put("byHand", byHand).put("at", System.currentTimeMillis()))
        retry()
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
