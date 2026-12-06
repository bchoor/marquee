package com.notdxbi.dxbi.tv.marquee

import android.app.Activity
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import timber.log.Timber

/**
 * clouddl "download first" sources (Bikram, 2026-12-04): playing one asks clouddl to download it, which takes a while.
 * Instead of the player calling it DOWN, a screen in the player's place shows clouddl's progress (marquee-server's
 * GET /clouddl/status) and plays it when it is ready; the Sources cards say DOWNLOADING 42% meanwhile.
 */
object clouddl {
    /** One swarm as clouddl last said */
    data class Status(val percent: Int, val speed: Long, val size: Long, val done: Long, val eta: Long, val ready: Boolean, val state: String, val seeds: Int = -1, val peers: Int = -1, val cancelIn: Long = -1) {
        /** Nobody is sharing it: it will never finish (clouddl shows 0 seeds); the server cancels it after [cancelIn] s */
        val noSeeds get() = !ready && seeds == 0 && state != "cached" && state != "completed" && state != SENT
        /** Sent from this TV, not on clouddl's list yet (Bikram, 2026-12-05: "at least acknowledge locally") */
        val sent get() = state == SENT
        /** Minutes until the server cancels a swarm without seeds, rounded up; null when it hasn't said */
        val cancelMin get() = if (cancelIn >= 0) (cancelIn + 59) / 60 else null
        /** The Sources card's flag */
        val badge get() = when {
            sent -> "SENT TO clouddl · WAITING"
            noSeeds -> "NO SEEDS FOUND" + (cancelMin?.let { " · CANCELLING IN $it MIN" } ?: "")
            else -> "DOWNLOADING $percent%"
        }
    }

    private const val SENT = "sent"
    /** How long a Download this TV sent is remembered while clouddl doesn't list it (debug builds: testclouddlSentMs) */
    @Volatile internal var sentFor = 30 * 60_000L

    /** By lower-case info hash: when this TV sent it, until clouddl lists it, it is stopped, or [sentFor] passes (memory only) */
    private val sent = ConcurrentHashMap<String, Long>()

    /** Download was pressed: the card says SENT TO clouddl at once and picking it again never offers Download */
    fun markSent(hash: String) { sent[hash] = System.currentTimeMillis(); note("sent $hash: remembered locally") }

    /** The local entry, while it is fresh */
    private fun sentStatus(hash: String): Status? {
        val at = sent[hash] ?: return null
        if (System.currentTimeMillis() - at > sentFor) { sent.remove(hash); note("sent $hash: dropped, clouddl never listed it in ${sentFor / 1000} s"); return null }
        return Status(0, 0, 0, 0, 0, false, SENT)
    }

    /** By lower-case info hash: every download this TV has seen on the account */
    private val known = ConcurrentHashMap<String, Status>()
    @Volatile private var askedAt = 0L

    private val HASH = Regex("""(?<![0-9a-fA-F])[0-9a-fA-F]{40}(?![0-9a-fA-F])""")

    /** The swarm's info hash: the add-on's, else the one in swarmio's link (/resolve/clouddl/<key>/<hash>/…) */
    fun hashOf(s: Source): String? =
        s.json.optString("infoHash").lowercase().takeIf { it.length == 40 } ?: HASH.find(s.url)?.value?.lowercase()

    /** A clouddl source that isn't cached yet, with a server that can say how it is going */
    fun waits(s: Source): Boolean = s.pending && s.provider == "clouddl" && hashOf(s) != null && MarqueeServer.has("clouddl")

    /** clouddl's progress for a source, as last read; null when it isn't downloading on the account */
    fun status(s: Source): Status? = if (s.pending && s.provider == "clouddl") hashOf(s)?.let { statusOf(it) } else null

    /** clouddl's word on a hash, else this TV's own note that it was sent */
    private fun statusOf(hash: String): Status? = known[hash] ?: sentStatus(hash)

    /** Reads the given hashes from the server (blocking, off the main thread); what it says is kept for [status] */
    fun fetch(hashes: Collection<String>): Map<String, Status> {
        if (hashes.isEmpty() || !MarqueeServer.connected) return emptyMap()
        val url = MarqueeServer.normal(MarqueeServer.address) + "/clouddl/status?hash=" + hashes.joinToString(",")
        MarqueeServer.http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("clouddl status ${r.code}")
            val all = JSONObject(r.body?.string().orEmpty()).optJSONObject("swarms") ?: JSONObject()
            val out = HashMap<String, Status>()
            for (h in all.keys()) {
                val o = all.optJSONObject(h) ?: continue
                val s = Status(o.optDouble("percent", 0.0).toInt().coerceIn(0, 100), o.optLong("speed"), o.optLong("size"),
                    o.optLong("done"), o.optLong("eta"), o.optBoolean("ready"), o.optString("state"), o.optInt("seeds", -1), o.optInt("peers", -1),
                    o.optLong("cancelIn", -1))
                out[h] = s
                known[h] = s
                // clouddl lists it now: the local entry has done its job
                if (sent.remove(h) != null) note("sent $h: clouddl lists it, local entry dropped")
            }
            // asked about and not on the account (stopped, or cancelled for no seeds): back to DOWNLOAD FIRST
            for (h in hashes) if (h !in out) known.remove(h)
            return out
        }
    }

    /** Deletes the download on clouddl (POST /clouddl/cancel); null when done, else what went wrong */
    fun cancel(hash: String): String? = try {
        val url = MarqueeServer.normal(MarqueeServer.address) + "/clouddl/cancel?hash=" + hash
        val body = with(okhttp3.RequestBody.Companion) { ByteArray(0).toRequestBody(null) }
        MarqueeServer.http.newCall(Request.Builder().url(url).post(body).build()).execute().use { r ->
            // 404: clouddl no longer holds it, which is what Stop asked for
            if (r.isSuccessful || r.code == 404) { known.remove(hash); sent.remove(hash); null } else "clouddl HTTP ${r.code}"
        }
    } catch (e: Exception) { e.message ?: e.javaClass.simpleName }

    /**
     * The Sources cards: reads the progress of the clouddl downloads among [sources] in the background (at most once
     * every 5 s) and calls [changed] on the main thread when any of them says something new.
     */
    fun refresh(scope: CoroutineScope, sources: List<Source>, changed: () -> Unit) {
        val hashes = sources.filter { it.pending && it.provider == "clouddl" }.mapNotNull { hashOf(it) }.distinct()
        if (hashes.isEmpty() || !MarqueeServer.connected) return
        val now = System.currentTimeMillis()
        if (now - askedAt < 4_000L) return
        askedAt = now
        scope.launch {
            // the local notes count too: one that runs out (clouddl never listed it) redraws its card as DOWNLOAD FIRST
            val before = hashes.associateWith { known[it] to sent.containsKey(it) }
            try {
                withContext(Dispatchers.IO) {
                    // the first look after the app starts: read the server's features now, never skip because they aren't in yet
                    if (!MarqueeServer.has("clouddl")) MarqueeServer.refreshFeatures()
                    if (MarqueeServer.has("clouddl")) fetch(hashes)
                }
            } catch (_: Exception) { return@launch }
            hashes.forEach { sentStatus(it) } // drops the notes that ran out
            if (hashes.any { (known[it] to sent.containsKey(it)) != before[it] }) changed()
        }
    }

    /** What the screen plays once the download is ready (Play.start again, past this screen); kept while it is up */
    @Volatile internal var onReady: ((Activity) -> Unit)? = null
    @Volatile internal var waiting: Source? = null
    @Volatile internal var waitingTitle = ""

    /** Opens the screen for [source] in the player's place */
    fun open(context: Context, source: Source, title: String, play: (Activity) -> Unit) {
        waiting = source
        waitingTitle = title
        onReady = play
        val intent = Intent(context, clouddlActivity::class.java)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun note(text: String) { if (LogFile.debugLogging) Timber.tag("Marqueeclouddl").d(text) }
}
