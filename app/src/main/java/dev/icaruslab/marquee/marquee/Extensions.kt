package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Content extensions on the Marquee server (marquee-server docs/extensions.md). Each one the TV turns on in
 * Settings → Extensions becomes an add-on (the server's Stremio view of it), so its rows, title pages and
 * sources use the app's own screens, and gets its own page in the side menu. Its rows stay off Home.
 * Off unless turned on: with none on, nothing here is asked for.
 */
object Extensions {
    /** Add-on ids of extensions: "marquee.extension.<extension id>" */
    private const val PREFIX = "marquee.extension."
    /** Side menu keys of extension pages: "extension:<extension id>" */
    const val PAGE = "extension:"

    class Info(val id: String, val name: String, val up: Boolean, val signIn: Boolean)

    private val JSON = "application/json".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val base get() = MarqueeServer.normal(MarqueeServer.address)

    /** The extensions this TV turned on, as "id=Name" lines (kept with the name, so the side menu needs no call) */
    val on: List<Pair<String, String>>
        get() = if (!MarqueeServer.connected) emptyList() else onSet().mapNotNull { l ->
            l.split('=', limit = 2).takeIf { it.size == 2 && it[0].isNotEmpty() }?.let { it[0] to it[1] }
        }.sortedBy { it.second }

    private fun onSet(): Set<String> = Prefs.set("extensions_on").ifEmpty { Prefs.set("plugins_on") }

    fun setOn(id: String, name: String, yes: Boolean) {
        val next = onSet().filterNot { it.startsWith("$id=") }.toSet().let { if (yes) it + "$id=$name" else it }
        Prefs.setSet("plugins_on", emptySet()) // the key an earlier release used: read above until this first save
        Prefs.setSet("extensions_on", next)
    }

    fun isOn(id: String) = on.any { it.first == id }

    /** Extensions whose add-on view lists rows: only these get a page in the side menu (the others, downloads only, have nothing to show there) */
    fun hasRows(id: String) = Prefs.set("extensions_rows").contains(id)

    /** Records which of the [seen] extensions list rows; extensions not seen this time keep their last answer */
    fun noteRows(seen: Set<String>, withRows: Set<String>) = Prefs.setSet("extensions_rows", (Prefs.set("extensions_rows") - seen) + withRows)

    /** Whether an add-on is an extension's (its rows go on the extension's page, not Home) */
    fun owns(a: Addon) = a.id.startsWith(PREFIX)
    fun extensionOf(a: Addon) = a.id.removePrefix(PREFIX)

    /** An extension's title or episode id ("<extension>:…") */
    fun ownsId(id: String) = on.any { id.startsWith(it.first + ":") }

    /** The server's extensions (GET /extensions); empty without a server or on any error */
    suspend fun list(): List<Info> = if (!MarqueeServer.connected) emptyList() else withContext(Dispatchers.IO) {
        try {
            MarqueeServer.http.newCall(Request.Builder().url("$base/extensions").cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                if (!r.isSuccessful) return@use emptyList()
                JSONObject(r.body?.string().orEmpty()).optJSONArray("extensions").objects().map { p ->
                    val m = p.optJSONObject("manifest")
                    Info(p.optString("id"), m?.optString("name")?.ifEmpty { null } ?: p.optString("id"), p.optBoolean("up"),
                        m?.optJSONArray("capabilities").strings().contains("signin"))
                }.filter { it.id.isNotEmpty() }
            }
        } catch (err: Exception) { LogFile.failed("Extensions.list", err); emptyList() } // why: an unreadable value reads as the default
    }

    /** The turned-on extensions as add-ons, after the account's own; an extension that is down is left out */
    suspend fun addons(): List<Addon> = on.mapNotNull { (id, _) ->
        val url = "$base/extensions/$id/stremio/manifest.json"
        try { Api.read(url, 10_000) { Addon(url, it) } } catch (err: Exception) {
            // why: "not found" means the server no longer has an extension this TV turned on, which is normal (it is
            // back if the server gets it again); no answer or a server error leaves this part out and is a failure
            if ((err as? ApiError)?.code != 404) LogFile.failed("Extensions.addons", err)
            null
        }
    }

    // ---- Sign-in (device code) ----
    class Code(val code: String, val url: String, val intervalS: Int)

    /** Whether the extension is signed in, and as whom ("" when it doesn't say) */
    suspend fun signedIn(id: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            MarqueeServer.http.newCall(Request.Builder().url("$base/extensions/$id/signin").cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                if (!r.isSuccessful) return@use false to ""
                JSONObject(r.body?.string().orEmpty()).let { it.optBoolean("signed_in") to it.optString("account") }
            }
        } catch (err: Exception) { LogFile.failed("Extensions.signedIn", err); false to "" } // why: not reachable: shown as signed out
    }

    suspend fun signInStart(id: String): Code? = withContext(Dispatchers.IO) {
        try { post("$base/extensions/$id/signin/start", JSONObject())?.let { Code(it.optString("code"), it.optString("url"), it.optInt("interval_s", 5).coerceIn(2, 30)) } }
        catch (err: Exception) { LogFile.failed("Extensions.signInStart", err); null } // why: no answer leaves this part out; the screen shows what it has
    }

    /** "pending", "done", "expired" or "error" */
    suspend fun signInPoll(id: String): String = withContext(Dispatchers.IO) {
        try { post("$base/extensions/$id/signin/poll", JSONObject())?.optString("state")?.ifEmpty { null } ?: "error" } catch (err: Exception) { LogFile.failed("Extensions.signInPoll", err); "error" } // why: an unreadable value reads as the default
    }

    // ---- Progress ----
    /**
     * Where an extension episode was left ("<extension>:<series>:<season>:<episode>"), for the extension's own Up next
     * (POST /extensions/{id}/stream/progress). Sent when the player closes or the episode finishes.
     */
    fun progress(videoId: String, ms: Long, durationMs: Long) {
        val id = on.firstOrNull { videoId.startsWith(it.first + ":") }?.first ?: return
        val f = videoId.removePrefix("$id:").split(':')
        if (f.size < 3 || durationMs <= 0) return
        val season = f[f.size - 2].toIntOrNull() ?: return
        val episode = f[f.size - 1].toIntOrNull() ?: return
        val body = JSONObject().put("series", f.dropLast(2).joinToString(":")).put("season", season).put("episode", episode)
            .put("ms", ms).put("duration_ms", durationMs)
        scope.launch { try { post("$base/extensions/$id/stream/progress", body) } catch (err: Exception) { LogFile.failed("extension progress report", err) } }
    }

    private fun post(url: String, body: JSONObject): JSONObject? =
        MarqueeServer.http.newCall(Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).build()).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty().ifEmpty { "{}" })
        }

    // ---- Profile ----
    /**
     * The profile in use on this TV. Profiles come only from accounts: a Nuvio account's profiles ("" is its first),
     * and the Stremio account's one profile ("" when it is the only account, [STREMIO] beside a Nuvio account).
     * Calls to the server carry it (X-Marquee-Profile), so Trakt and extensions answer for that profile.
     */
    val profile: String get() = Prefs.text("profile")

    /** The Stremio account's profile key when a Nuvio account is signed in too */
    const val STREMIO = "stremio"

    /** The profiles besides the first (Who's watching? lists them): none with a single account's single profile */
    val profiles: List<String> get() {
        val nuvio = Nuvio.profiles
        val stremio = Api.stremioProfiles.filter { !it.master }.map { it.key }
        if (nuvio.isEmpty()) return stremio
        return nuvio.drop(1).map { it.key } + if (Api.authKey != null) listOf(STREMIO) + stremio else emptyList()
    }

    /** The profiles of every signed-in account as the server's dashboard lists them: [{"key","name","account"}], as JSON text */
    fun profileList(): String {
        val out = org.json.JSONArray()
        fun add(key: String, name: String, account: String) = out.put(org.json.JSONObject().put("key", key).put("name", name).put("account", account))
        if (Nuvio.signedIn) {
            Nuvio.profiles.forEach { add(it.key, it.name, "Nuvio") }
            if (Api.authKey != null) stremioEntries(STREMIO).forEach { add(it.first, it.second, "Stremio") }
        } else if (Api.authKey != null) stremioEntries("").forEach { add(it.first, it.second, "Stremio") }
        return out.toString()
    }

    /** The Stremio account's profiles as (key, name): its own under [own], then each sub-profile; just the one when it has one */
    private fun stremioEntries(own: String): List<Pair<String, String>> =
        Api.stremioProfiles.map { (if (it.master) own else it.key) to it.name }.ifEmpty { listOf(own to "Stremio") }

    /** The account a profile's add-ons and library come from */
    fun isStremio(name: String) = !Nuvio.signedIn || name == STREMIO || Api.stremioProfiles.any { it.key == name }

    /** Sets this TV's profile */
    fun useProfile(name: String) {
        val changed = name != profile
        Prefs.setText("profile", name)
        // that profile's favourites, recents and settings from the server, whichever screen switched it
        if (changed) PrefsSync.pullSoon()
    }

    /** How a profile reads on screen: its Nuvio name, else "Stremio" */
    fun profileLabel(name: String) = Nuvio.profile(name)?.name ?: Api.stremioProfiles.firstOrNull { it.key == name }?.name ?: "Stremio"

    /** The account a profile comes from, as shown under its name */
    fun accountLabel(name: String) = if (isStremio(name)) "Stremio" else "Nuvio"

    /** A name the server takes: lower case letters, digits and dashes, up to 32 */
    fun profileName(typed: String): String =
        typed.trim().lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-').take(32).let { if (it == "main") "" else it }
}
