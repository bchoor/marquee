package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Favourites, recents and settings kept on the Marquee server (GET/PUT /prefs), one key at a time, so
 * every TV shows the same ones for a profile.
 *
 * - Per profile: Live TV favourite and recent channels (live_fav/<channel>, live_recent/<channel>),
 *   pinned collections and the add-on order (setting/pinned_collections, setting/addon_order).
 * - The household (server profile ""): the channel playlist and guide (setting/live_playlist, setting/live_epg).
 * - Sign-ins and tokens never leave this TV.
 *
 * This TV keeps its own copy (Store, Prefs) and works the same with no server or with the server down.
 * A change is sent at once; one the server didn't take yet waits in "prefs_pending" and goes on the next pull.
 * A pull takes the server's copy; the first pull of a profile sends this TV's own up instead of losing it.
 */
object PrefsSync {
    private val JSON = "application/json".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Household-wide settings: Prefs key to server key */
    private val HOUSEHOLD = mapOf("live_playlist" to "setting/live_playlist", "live_epg" to "setting/live_epg")
    /** Per-profile settings: Prefs key to server key */
    private val PROFILE = mapOf("pinned_collections" to "setting/pinned_collections", "addon_order" to "setting/addon_order", HomeCatalogs.PREF to "setting/home_rows")
    private const val FAV = "live_fav/"
    private const val RECENT = "live_recent/"

    /** The server's name for this TV's profile ("" is the household there, so every profile gets an "@") */
    private fun serverProfile() = "@" + Extensions.profile

    private fun base(): String? = MarqueeServer.address.takeIf { it.isNotEmpty() }?.let { MarqueeServer.normal(it) }

    // ---- changes made on this TV ----

    /** A Prefs text setting changed on this TV (Prefs.setText calls it); others are ignored */
    fun setting(prefsKey: String, value: String) {
        HOUSEHOLD[prefsKey]?.let { send("", it, value) }
        PROFILE[prefsKey]?.let { send(serverProfile(), it, value) }
    }
    fun favourite(channel: String, on: Boolean, at: Long) = send(serverProfile(), FAV + channel, if (on) true else null, at)
    fun recent(channel: String, at: Long) = send(serverProfile(), RECENT + channel, true, at)
    fun recentGone(channels: Collection<String>) = channels.forEach { send(serverProfile(), RECENT + it, null) }

    /**
     * The profiles this TV shows on Who's watching? (every signed-in account's), for the server's dashboard:
     * the household key setting/profiles, sent only when they changed since the last time it was sent.
     */
    fun profiles() {
        val list = Extensions.profileList()
        if (list == "[]" || list == Prefs.text("profiles_sent") || !MarqueeServer.connected) return
        Prefs.setTextQuiet("profiles_sent", list)
        send("", "setting/profiles", list)
    }

    /** One key's change (a String or true; null: gone): kept as pending, then sent */
    private fun send(profile: String, key: String, value: Any?, at: Long = System.currentTimeMillis()) {
        if (!MarqueeServer.connected) return
        val entry = JSONObject().put("p", profile).put("k", key).put("at", at).put("v", value ?: JSONObject.NULL).toString()
        synchronized(this) {
            Prefs.setSetQuiet("prefs_pending", Prefs.set("prefs_pending").filterNot { same(it, profile, key) }.toSet() + entry)
        }
        scope.launch { lock.withLock { flush() } }
    }

    private fun same(entry: String, profile: String, key: String) = try {
        JSONObject(entry).let { it.optString("p") == profile && it.optString("k") == key }
    } catch (err: Exception) { LogFile.failed("PrefsSync.same", err); true } // why: an unreadable entry counts as the same one, so it is replaced

    /** Sends every pending change; a change the server took (or refused as older or bad) leaves the list */
    private fun flush() {
        val b = base() ?: return
        for (entry in Prefs.set("prefs_pending")) {
            val e = try { JSONObject(entry) } catch (err: Exception) { LogFile.failed("PrefsSync.flush", err); drop(entry); continue } // why: an unreadable value reads as the default
            val v = e.opt("v")
            val body = JSONObject().put("key", e.optString("k")).put("at", e.optLong("at"))
                .apply { if (v == null || v == JSONObject.NULL) put("deleted", true) else put("value", v) }
            val url = (b + "/prefs").toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("profile", e.optString("p"))?.build() ?: return
            val code = try {
                MarqueeServer.http.newCall(Request.Builder().url(url).put(body.toString().toRequestBody(JSON)).build()).execute().use { it.code }
            } catch (err: Exception) { LogFile.failed("PrefsSync.flush", err); return } // why: server down: try again on the next change or pull
            if (code in 200..299 || code == 409 || code == 400) drop(entry) else return
        }
    }

    private fun drop(entry: String) = synchronized(this) { Prefs.setSetQuiet("prefs_pending", Prefs.set("prefs_pending") - entry) }

    private fun pending(profile: String): Map<String, JSONObject> = Prefs.set("prefs_pending").mapNotNull {
        try { JSONObject(it) } catch (err: Exception) { LogFile.failed("PrefsSync.pending", err); null } // why: an unreadable value reads as the default
    }.filter { it.optString("p") == profile }.associateBy { it.optString("k") }

    // ---- the server's copy ----

    /** [pull] in the background (a profile switched) */
    fun pullSoon() { if (MarqueeServer.connected) scope.launch { pull() } }

    /** Sends what waits, then takes the server's copy for this profile and the household; true when this TV's own changed */
    suspend fun pull(): Boolean = withContext(Dispatchers.IO) {
        val b = base() ?: return@withContext false
        lock.withLock {
            flush()
            val me = serverProfile()
            val url = (b + "/prefs").toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("profile", me)?.build() ?: return@withLock false
            val rows = try {
                MarqueeServer.http.newCall(Request.Builder().url(url).cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                    if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).optJSONArray("prefs")
                }
            } catch (err: Exception) { LogFile.failed("PrefsSync.pull", err); null } ?: return@withLock false // why: not reachable: the kept copy stays
            val household = HashMap<String, Any>(); val mine = HashMap<String, JSONObject>()
            for (i in 0 until rows.length()) {
                val o = rows.optJSONObject(i) ?: continue
                if (o.optString("profile").isEmpty()) household[o.optString("key")] = o.opt("value") ?: "" else mine[o.optString("key")] = o
            }
            var changed = false
            // household settings: the server's wins; one it doesn't hold yet goes up from this TV
            val waitingHouse = pending("")
            for ((pk, sk) in HOUSEHOLD) {
                if (sk in waitingHouse) continue
                val v = household[sk] as? String
                if (v == null) { Prefs.text(pk).takeIf { it.isNotEmpty() }?.let { send("", sk, it) } }
                else if (v != Prefs.text(pk)) { Prefs.setTextQuiet(pk, v); changed = true }
            }
            // this profile: the first pull of a profile here sends this TV's own up; after that the server's copy wins
            // (a TV that never synced holds its own copy for the profile in use; one synced before holds its last profile's)
            val first = !Prefs.on("prefs_synced:$me", false) && Prefs.text("prefs_cache_profile").let { it == me || it.isEmpty() }
            val waiting = pending(me)
            for ((pk, sk) in PROFILE) {
                if (sk in waiting) continue
                val v = mine[sk]?.opt("value") as? String
                if (v == null) { if (first) Prefs.text(pk).takeIf { it.isNotEmpty() }?.let { send(me, sk, it) } else if (Prefs.text(pk).isNotEmpty()) { Prefs.setTextQuiet(pk, ""); changed = true } }
                else if (v != Prefs.text(pk)) { Prefs.setTextQuiet(pk, v); changed = true }
            }
            val fav = HashMap<String, Long>(); val recent = HashMap<String, Long>()
            for ((k, o) in mine) {
                if (k.startsWith(FAV)) fav[k.removePrefix(FAV)] = o.optLong("at")
                if (k.startsWith(RECENT)) recent[k.removePrefix(RECENT)] = o.optLong("at")
            }
            if (first) {
                Store.liveFav().forEach { (c, at) -> if (c !in fav) { fav[c] = at; send(me, FAV + c, true, at) } }
                Store.liveRecent().forEach { (c, at) -> if (c !in recent) { recent[c] = at; send(me, RECENT + c, true, at) } }
            }
            // a change still waiting to go keeps this TV's own value
            for ((k, e) in waiting) {
                val on = e.opt("v").let { it != null && it != JSONObject.NULL }
                val c = k.substringAfter('/')
                if (k.startsWith(FAV)) { if (on) fav[c] = e.optLong("at") else fav.remove(c) }
                if (k.startsWith(RECENT)) { if (on) recent[c] = e.optLong("at") else recent.remove(c) }
            }
            if (Store.replaceLive(fav, recent)) changed = true
            Prefs.setTextQuiet("prefs_cache_profile", me)
            Prefs.setOnQuiet("prefs_synced:$me", true)
            changed
        }
    }
}
