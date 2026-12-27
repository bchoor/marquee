package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * A Nuvio account, beside the Stremio one: sign in (TV code or email), the account's profiles (names,
 * pictures, PIN locks, in the account's order) and each profile's add-ons. Nuvio's backend is found at
 * run time from its discovery file, so no key is built into the app. The sign-in stays on this TV.
 *
 * Profiles map onto Marquee's: the account's first profile is the main one (""), the others are keyed by
 * their name as Marquee writes it ([Extensions.profileName]), so "Kids" is "kids" everywhere else in the app.
 */
object Nuvio {
    private const val OFFICIAL = "https://api.nuvio.tv/.well-known/nuvio"
    /** Nuvio's own discovery file; a debug build can be pointed at a stand-in (tools/screens/tests/nuvio-account.sh) */
    private val DISCOVERY get() = if (dev.icaruslab.marquee.BuildConfig.DEBUG) Prefs.text("test_nuvio").ifEmpty { OFFICIAL } else OFFICIAL
    private val JSON = "application/json".toMediaType()
    private val http by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }
    private val refreshing = Mutex()

    class Profile(val index: Int, val key: String, val name: String, val avatar: String, val color: String,
                  val pin: Boolean, val primaryAddons: Boolean)

    class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val shortUrl: String, val every: Long, val expiresAt: Long)

    // ---- State, all on this TV ----
    private val backend get() = Prefs.text("nuvio_backend")
    private val anonKey get() = Prefs.text("nuvio_anon")
    private val access get() = Prefs.text("nuvio_access")
    private val refresh get() = Prefs.text("nuvio_refresh")
    private val expires get() = Prefs.text("nuvio_expires").toLongOrNull() ?: 0L

    val signedIn get() = refresh.isNotEmpty() && backend.isNotEmpty()
    val email get() = Prefs.text("nuvio_email")

    /** The account's profiles as last read, in the account's order (empty when signed out) */
    val profiles: List<Profile>
        get() {
            if (!signedIn) return emptyList()
            val a = try { JSONArray(Prefs.text("nuvio_profiles").ifEmpty { "[]" }) } catch (err: Exception) { LogFile.failed("Nuvio", err); JSONArray() } // why: an unreadable value reads as the default
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
                Profile(it.optInt("index"), it.optString("key"), it.optString("name"), it.optString("avatar"),
                    it.optString("color"), it.optBoolean("pin"), it.optBoolean("primaryAddons"))
            }
        }

    fun profile(key: String) = profiles.firstOrNull { it.key == key }
    fun avatar(key: String) = profile(key)?.avatar.orEmpty()
    fun locked(key: String) = profile(key)?.pin == true

    // ---- Backend ----
    /** Reads where Nuvio's backend is and its public key (once; kept for later launches) */
    private suspend fun discover() = withContext(Dispatchers.IO) {
        if (backend.isNotEmpty() && anonKey.isNotEmpty()) return@withContext
        val d = http.newCall(Request.Builder().url(DISCOVERY).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiError("Nuvio answered ${r.code}")
            JSONObject(r.body?.string().orEmpty())
        }
        val url = d.optString("backend_url").trimEnd('/')
        val key = d.optString("publishable_key")
        if (url.isEmpty() || key.isEmpty()) throw ApiError("Nuvio's discovery file has no backend")
        Prefs.setText("nuvio_backend", url)
        Prefs.setText("nuvio_anon", key)
    }

    private fun call(path: String, body: JSONObject?, token: String?, method: String = "POST"): Pair<Int, String> {
        val b = Request.Builder().url(backend + path).header("apikey", anonKey)
            .header("Authorization", "Bearer ${token ?: anonKey}")
        if (method == "GET") b.get() else b.method(method, (body ?: JSONObject()).toString().toRequestBody(JSON))
        return http.newCall(b.build()).execute().use { r -> r.code to r.body?.string().orEmpty() }
    }

    private fun message(text: String): String = try {
        val o = JSONObject(text)
        o.optString("msg").ifEmpty { o.optString("message") }.ifEmpty { o.optString("error_description") }.ifEmpty { o.optString("error") }
    } catch (err: Exception) { LogFile.failed("Nuvio.message", err); "" } // why: an unreadable value reads as the default

    private fun keep(o: JSONObject) {
        val a = o.optString("access_token")
        val r = o.optString("refresh_token")
        if (a.isEmpty() || r.isEmpty()) throw ApiError("Nuvio gave no session")
        Prefs.setText("nuvio_access", a)
        Prefs.setText("nuvio_refresh", r)
        Prefs.setText("nuvio_expires", (System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000).toString())
        o.optJSONObject("user")?.optString("email")?.takeIf { it.isNotEmpty() }?.let { Prefs.setText("nuvio_email", it) }
    }

    /**
     * A token good for a while yet: refreshed first when it runs out within a minute, or when Nuvio refused it
     * ([stale]: the token that was refused). One refresh at a time; a call that waited for one takes the token it got.
     */
    private suspend fun token(stale: String? = null): String = refreshing.withLock {
        if (stale != null && access.isNotEmpty() && access != stale) return@withLock access
        if (stale == null && access.isNotEmpty() && System.currentTimeMillis() < expires - 60_000) return@withLock access
        val (code, text) = withContext(Dispatchers.IO) { call("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh), null) }
        if (code in 400..499) { forget(); throw ApiError("Nuvio session ended: sign in again") }
        if (code !in 200..299) throw ApiError("Nuvio answered $code", code)
        keep(JSONObject(text))
        access
    }

    /** A signed-in call; a refused token is refreshed and the call made once more */
    private suspend fun authed(path: String, body: JSONObject?, method: String = "POST"): String = withContext(Dispatchers.IO) {
        val used = token()
        var (code, text) = call(path, body, used, method)
        if (code == 401) { val r = call(path, body, token(stale = used), method); code = r.first; text = r.second }
        if (code !in 200..299) throw ApiError(message(text).ifEmpty { "Nuvio answered $code" }, code)
        text
    }

    internal suspend fun rpc(name: String, params: JSONObject = JSONObject()) = authed("/rest/v1/rpc/$name", params)

    // ---- Sign in ----
    /**
     * The page a phone approves the code on: Nuvio's own account serves it at nuvio.tv (its API host has no such page,
     * api.nuvio.tv/link is a 404); a self-hosted Nuvio serves it beside its backend, as Nuvio's app does (ServerDiscovery)
     */
    private fun web(page: String) = if (DISCOVERY == OFFICIAL) "https://nuvio.tv/$page" else "$backend/$page"

    /** A code to approve on a phone (the QR leads there signed in, or the user types the short code) */
    suspend fun startTvLogin(nonce: String): DeviceCode = withContext(Dispatchers.IO) {
        discover()
        val params = JSONObject().put("p_device_nonce", nonce).put("p_redirect_base_url", web("link"))
            .put("p_device_type", "tv").put("p_device_name", Api.tvName)
        val (code, text) = call("/rest/v1/rpc/start_device_login_session", params, null)
        if (code !in 200..299) {
            // an older backend has only the first TV sign-in call (Nuvio's own fallback, AuthManager.startDeviceLoginSession)
            if (!message(text).lowercase().contains("could not find the function")) throw ApiError(message(text).ifEmpty { "Nuvio answered $code" })
            val (c2, t2) = call("/rest/v1/rpc/start_tv_login_session", JSONObject().put("p_device_nonce", nonce)
                .put("p_redirect_base_url", web("tv-login")).put("p_device_name", Api.tvName), null)
            if (c2 !in 200..299) throw ApiError(message(t2).ifEmpty { "Nuvio answered $c2" })
            val o = JSONArray(t2).optJSONObject(0) ?: throw ApiError("Nuvio gave no code")
            return@withContext DeviceCode(o.optString("code"), o.optString("code"), o.optString("web_url"), o.optString("web_url"),
                o.optLong("poll_interval_seconds", 3).coerceAtLeast(2) * 1000, parseTime(o.optString("expires_at")))
        }
        val o = JSONArray(text).optJSONObject(0) ?: throw ApiError("Nuvio gave no code")
        DeviceCode(o.optString("device_code"), o.optString("user_code"), o.optString("verification_uri_complete"),
            o.optString("verification_uri"), o.optLong("poll_interval_seconds", 3).coerceAtLeast(2) * 1000,
            parseTime(o.optString("expires_at")))
    }

    /** "pending", "approved", "expired"…: the code's state */
    suspend fun pollTvLogin(c: DeviceCode, nonce: String): String = withContext(Dispatchers.IO) {
        val (code, text) = call("/rest/v1/rpc/poll_tv_login_session", JSONObject().put("p_code", c.deviceCode).put("p_device_nonce", nonce), null)
        if (code !in 200..299) return@withContext "pending"
        JSONArray(text).optJSONObject(0)?.optString("status")?.lowercase() ?: "pending"
    }

    /** The approved code turned into this TV's session, then the account's profiles read */
    suspend fun finishTvLogin(c: DeviceCode, nonce: String) = withContext(Dispatchers.IO) {
        val (code, text) = call("/functions/v1/tv-logins-exchange", JSONObject().put("code", c.deviceCode).put("device_nonce", nonce), null)
        if (code !in 200..299) throw ApiError(message(text).ifEmpty { "Nuvio answered $code" })
        keep(JSONObject(text))
        pullProfiles()
    }

    /** Email and password; a wrong one throws with Nuvio's own words */
    suspend fun signIn(email: String, password: String) = withContext(Dispatchers.IO) {
        discover()
        val (code, text) = call("/auth/v1/token?grant_type=password", JSONObject().put("email", email.trim()).put("password", password), null)
        if (code !in 200..299) throw ApiError(message(text).ifEmpty { "Nuvio answered $code" })
        keep(JSONObject(text))
        if (Prefs.text("nuvio_email").isEmpty()) Prefs.setText("nuvio_email", email.trim())
        pullProfiles()
    }

    /** Signs this TV out of Nuvio: the Stremio account (if signed in) is its one profile again */
    fun signOut() {
        val was = Extensions.profile
        forget()
        if (was.isNotEmpty() && was !in Extensions.profiles) Prefs.setText("profile", "")
        Session.addons = emptyList()
    }

    private fun forget() {
        listOf("nuvio_access", "nuvio_refresh", "nuvio_expires", "nuvio_email", "nuvio_profiles", "nuvio_rows").forEach { Prefs.setText(it, "") }
    }

    // ---- Profiles ----
    /** Reads the account's profiles, their PIN locks and pictures; true when they changed */
    suspend fun pullProfiles(): Boolean = withContext(Dispatchers.IO) {
        if (!signedIn) return@withContext false
        val rows = JSONArray(rpc("sync_pull_profiles"))
        val locks = try { JSONArray(rpc("sync_pull_profile_locks")) } catch (err: Exception) { LogFile.failed("Nuvio.pullProfiles", err); JSONArray() } // why: an unreadable value reads as the default
        val pins = (0 until locks.length()).mapNotNull { locks.optJSONObject(it) }.associate { it.optInt("profile_index") to it.optBoolean("pin_enabled") }
        val list = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.sortedBy { it.optInt("profile_index") }
        val ids = list.mapNotNull { p -> p.optString("avatar_id").takeIf { it.isNotEmpty() && it != "null" && p.optString("avatar_url").let { u -> u.isEmpty() || u == "null" } } }
        val catalog = if (ids.isEmpty()) emptyMap() else avatarCatalog()
        val out = JSONArray()
        list.forEachIndexed { i, p ->
            val index = p.optInt("profile_index")
            val name = p.optString("name").ifEmpty { "Profile $index" }
            val url = p.optString("avatar_url").takeIf { it.startsWith("http") }
                ?: catalog[p.optString("avatar_id")].orEmpty()
            out.put(JSONObject().put("index", index).put("key", if (i == 0) "" else Extensions.profileName(name).ifEmpty { "profile-$index" })
                .put("name", name).put("avatar", url).put("color", p.optString("avatar_color_hex"))
                .put("pin", pins[index] == true).put("primaryAddons", p.optBoolean("uses_primary_addons")))
        }
        // the rows as Nuvio sent them: a change made here sends them back whole, so nothing it holds is lost
        Prefs.setText("nuvio_rows", JSONArray(list).toString())
        val changed = out.toString() != Prefs.text("nuvio_profiles")
        Prefs.setText("nuvio_profiles", out.toString())
        if (Extensions.profile.isNotEmpty() && profiles.none { it.key == Extensions.profile }) { Prefs.setText("profile", ""); Session.addons = emptyList() }
        changed
    }

    /** Adds a profile to the account (Nuvio holds up to 6) */
    suspend fun addProfile(name: String) = saveProfiles { rows ->
        if (rows.size >= MAX_PROFILES) throw ApiError("Nuvio holds up to $MAX_PROFILES profiles")
        val index = (rows.maxOfOrNull { it.optInt("profile_index") } ?: 0) + 1
        rows += JSONObject().put("profile_index", index).put("name", name)
            .put("avatar_color_hex", COLORS[(index - 1) % COLORS.size]).put("uses_primary_addons", false).put("uses_primary_plugins", false)
    }

    /** Renames a profile on the account; this TV keeps using it if it was in use */
    suspend fun renameProfile(key: String, name: String) {
        val p = profile(key) ?: return
        val using = Extensions.profile == key
        saveProfiles { rows -> rows.firstOrNull { it.optInt("profile_index") == p.index }?.put("name", name) }
        if (using) profiles.firstOrNull { it.index == p.index }?.let { Extensions.useProfile(it.key) }
    }

    /** Removes a profile from the account (never the first) */
    suspend fun removeProfile(key: String) {
        val p = profile(key) ?: return
        if (p.key.isEmpty()) return
        saveProfiles { rows -> rows.removeAll { it.optInt("profile_index") == p.index } }
    }

    /** Sends the account's profiles back to Nuvio with [edit] made, then reads them again */
    private suspend fun saveProfiles(edit: (MutableList<JSONObject>) -> Unit) {
        if (!signedIn) return
        // the account's current list first, so a change made on another device is kept, not written over
        pullProfiles()
        val a = JSONArray(Prefs.text("nuvio_rows").ifEmpty { "[]" })
        val rows = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.toMutableList()
        edit(rows)
        fun JSONObject.v(k: String): Any = opt(k)?.takeIf { it != JSONObject.NULL && it.toString().isNotEmpty() && it.toString() != "null" } ?: JSONObject.NULL
        val out = JSONArray()
        for (r in rows) out.put(JSONObject().put("profile_index", r.optInt("profile_index")).put("name", r.optString("name"))
            .put("avatar_color_hex", r.v("avatar_color_hex")).put("uses_primary_addons", r.optBoolean("uses_primary_addons"))
            .put("uses_primary_plugins", r.optBoolean("uses_primary_plugins"))
            .put("avatar_id", if (r.v("avatar_url") == JSONObject.NULL) r.v("avatar_id") else JSONObject.NULL).put("avatar_url", r.v("avatar_url"))
            .put("profile_background_id", r.v("profile_background_id")).put("profile_background_url", r.v("profile_background_url")))
        rpc("sync_push_profiles", JSONObject().put("p_client_max_profiles", MAX_PROFILES).put("p_profiles", out))
        if (LogFile.debugLogging) Timber.tag("MarqueeNuvio").d("pushed profiles: ${rows.joinToString(",") { it.optString("name") }}")
        pullProfiles()
    }

    private const val MAX_PROFILES = 6
    private val COLORS = listOf("#1E88E5", "#E53935", "#43A047", "#FB8C00", "#8E24AA", "#00ACC1")

    /** Nuvio's stock pictures: id to its public address */
    private suspend fun avatarCatalog(): Map<String, String> = try {
        val a = JSONArray(rpc("get_avatar_catalog"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { o ->
            val path = o.optString("storage_path").trimStart('/')
            o.optString("id") to (if (path.startsWith("http")) path else "$backend/storage/v1/object/public/avatars/$path")
        }
    } catch (err: Exception) { LogFile.failed("Nuvio.avatarCatalog", err); emptyMap() } // why: an unreadable value reads as the default

    /** Checks a profile's PIN with Nuvio: null when right, else what to tell the user */
    suspend fun checkPin(key: String, pin: String): String? {
        val p = profile(key) ?: return null
        val o = JSONArray(rpc("verify_profile_pin", JSONObject().put("p_profile_id", p.index).put("p_pin", pin))).optJSONObject(0)
        if (o?.optBoolean("unlocked") == true) return null
        val wait = o?.optInt("retry_after_seconds") ?: 0
        return if (wait > 0) "Too many tries. Try again in $wait seconds." else "Wrong PIN"
    }

    // ---- Add-ons ----
    /** The profile's add-ons in the account's order, switched-off ones left out (a profile set to share the main one's reads those) */
    suspend fun addons(key: String): List<Addon> = coroutineScope {
        val p = profile(key) ?: profiles.firstOrNull() ?: return@coroutineScope emptyList()
        val id = if (p.key.isNotEmpty() && p.primaryAddons) 1 else p.index
        val owner = JSONObject("{\"v\":${rpc("get_sync_owner")}}").optString("v")
        val q = "/rest/v1/addons?select=url,name,enabled,sort_order&user_id=eq.${URLEncoder.encode(owner, "UTF-8")}&profile_id=eq.$id&order=sort_order.asc"
        val rows = JSONArray(authed(q, null, "GET"))
        (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { it.optBoolean("enabled", true) }
            .map { it.optString("url").trim() }
            .filter { it.startsWith("http") }
            .map { u -> if (u.substringBefore('?').endsWith("/manifest.json")) u else u.substringBefore('?').trimEnd('/') + "/manifest.json" + u.substringAfter('?', "").let { if (it.isEmpty()) "" else "?$it" } }
            .map { u -> async { Api.manifest(u)?.let { Addon(u, it) } } }
            .awaitAll().filterNotNull()
            .also { list -> if (LogFile.debugLogging) Timber.tag("MarqueeNuvio").d("addons ${Extensions.profileLabel(key)}: ${list.joinToString(",") { it.name }}") }
    }

    // ---- My List (the profile's library in the account, as Nuvio's own apps keep it: sync_*_library RPCs) ----
    /** The account's id for a profile: the main profile is 1 */
    private fun profileId(key: String) = (profile(key) ?: profiles.firstOrNull())?.index ?: 1

    /** This TV's sync client id, which Nuvio records with each change it makes (letters, digits, - and _) */
    private val clientId: String get() = Prefs.text("nuvio_client").ifEmpty {
        ("marquee-" + java.util.UUID.randomUUID().toString().replace("-", "")).also { Prefs.setText("nuvio_client", it) }
    }

    /** The profile's My List, newest first */
    suspend fun library(key: String): List<Item> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Pair<Item, Long>>()
        var offset = 0
        while (true) {
            val page = JSONArray(rpc("sync_pull_library", JSONObject().put("p_profile_id", profileId(key)).put("p_limit", 200).put("p_offset", offset)))
            for (i in 0 until page.length()) {
                val o = page.optJSONObject(i) ?: continue
                fun t(k: String) = o.optString(k).takeIf { it != "null" }.orEmpty()
                val id = t("content_id").takeIf { it.isNotEmpty() } ?: continue
                out += Item(id, t("content_type"), t("name"), t("poster"), t("background"), t("description"), t("release_info"),
                    rating = o.optDouble("imdb_rating", 0.0).takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.1f", it) }.orEmpty()) to o.optLong("added_at")
            }
            if (page.length() < 200) break
            offset += 200
        }
        out.sortedByDescending { it.second }.map { it.first }
    }

    /** Adds a title to the profile's My List ([on]) or takes it off */
    suspend fun setInLibrary(key: String, item: Item, on: Boolean) {
        val type = if (item.type == "movie") "movie" else "series"
        val params = JSONObject().put("p_profile_id", profileId(key)).put("p_origin_client_id", clientId)
        if (on) rpc("sync_push_library_items", params.put("p_items", JSONArray().put(JSONObject()
            .put("content_id", item.id).put("content_type", type).put("name", item.name)
            .put("poster", item.poster.ifEmpty { null } ?: JSONObject.NULL).put("poster_shape", "POSTER")
            .put("background", item.background.ifEmpty { null } ?: JSONObject.NULL)
            .put("description", item.description.ifEmpty { null } ?: JSONObject.NULL)
            .put("release_info", item.year.ifEmpty { null } ?: JSONObject.NULL)
            .put("imdb_rating", item.rating.toDoubleOrNull() ?: JSONObject.NULL)
            .put("genres", JSONArray()).put("addon_base_url", JSONObject.NULL).put("added_at", System.currentTimeMillis()))))
        else rpc("sync_delete_library_items", params.put("p_keys", JSONArray().put(JSONObject().put("content_id", item.id).put("content_type", type))))
    }

    // ---- Watched marks (sync_*_watched_items, as Nuvio's own apps keep them) ----
    /** The profile's watched films ("tt…") and episodes ("tt…:season:episode"), every page of them */
    suspend fun watched(key: String): Set<String> = withContext(Dispatchers.IO) {
        val out = HashSet<String>()
        var page = 1
        while (true) {
            val rows = JSONArray(rpc("sync_pull_watched_items", JSONObject().put("p_profile_id", profileId(key)).put("p_page", page).put("p_page_size", WATCHED_PAGE)))
            for (i in 0 until rows.length()) {
                val o = rows.optJSONObject(i) ?: continue
                val id = o.optString("content_id").takeIf { it.startsWith("tt") } ?: continue
                if (!o.isNull("season") && !o.isNull("episode")) out += "$id:${o.optInt("season")}:${o.optInt("episode")}"
                else if (o.optString("content_type") == "movie") out += id
            }
            if (rows.length() < WATCHED_PAGE) break
            page++
        }
        out
    }
    /** As Nuvio's own app asks: under the server's row limit, so a short page is the last */
    private const val WATCHED_PAGE = 900

    /** One queued change of [AccountWatched]: films or episodes of a title watched or not */
    suspend fun setWatched(job: JSONObject) {
        val id = job.getString("id")
        val movie = job.optString("type") == "movie"
        val videos = job.getJSONArray("videos").let { a -> (0 until a.length()).map { a.getString(it) } }
        val spots = videos.map { v ->
            val parts = v.split(':')
            if (movie || parts.size < 3) null else parts[parts.size - 2].toIntOrNull()?.let { s -> parts.last().toIntOrNull()?.let { s to it } }
        }.filter { movie || it != null }
        if (spots.isEmpty()) return
        fun params() = JSONObject().put("p_profile_id", profileId(job.optString("profile"))).put("p_origin_client_id", clientId)
        if (job.getBoolean("on")) rpc("sync_push_watched_items", params().put("p_items", JSONArray(spots.map {
            JSONObject().put("content_id", id).put("content_type", if (movie) "movie" else "series").put("title", job.optString("name"))
                .put("season", it?.first ?: JSONObject.NULL).put("episode", it?.second ?: JSONObject.NULL).put("watched_at", job.optLong("at"))
        }))) else rpc("sync_delete_watched_items", params().put("p_keys", JSONArray(spots.map {
            JSONObject().put("content_id", id).apply { it?.let { (s, e) -> put("season", s).put("episode", e) } }
        })))
        // marked by hand: no paused spot is left to come back in Continue watching
        if (job.getBoolean("on") && job.optBoolean("byHand")) rpc("sync_delete_watch_progress",
            params().put("p_keys", JSONArray(spots.map { it?.let { (s, e) -> "${id}_s${s}e$e" } ?: id })))
    }

    /**
     * The profile's progress as Nuvio keeps it (sync_pull_watch_progress: position and duration in ms, last_watched in
     * epoch ms), shaped as Stremio library entries so Continue watching reads it as it reads the Stremio library
     *. One entry per title, its latest play;
     * a title past 90% is left out, as Nuvio does. Names and posters come from the add-ons' details.
     */
    suspend fun progress(key: String): List<JSONObject> = withContext(Dispatchers.IO) {
        val rows = JSONArray(rpc("sync_pull_watch_progress", JSONObject().put("p_profile_id", profileId(key))))
        val latest = mutableMapOf<String, JSONObject>()
        for (i in 0 until rows.length()) {
            val o = rows.optJSONObject(i) ?: continue
            val id = o.optString("content_id").takeIf { it.isNotEmpty() && it != "null" } ?: continue
            if (o.optLong("last_watched") > (latest[id]?.optLong("last_watched") ?: -1)) latest[id] = o
        }
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        fun finished(o: JSONObject) = o.optLong("duration").let { d -> d > 0 && o.optLong("position") >= d * 0.9 }
        // left part-way, or a show whose last episode was finished (its next episode is Up next)
        val open = latest.values.filter { o -> o.optLong("duration") > 0 && o.optLong("position") > 0 &&
                (!finished(o) || o.optString("content_type") != "movie") }
            .sortedByDescending { it.optLong("last_watched") }.take(20)
        coroutineScope {
            open.map { o -> async {
                val type = if (o.optString("content_type") == "movie") "movie" else "series"
                val m = Session.meta(type, o.optString("content_id"))
                val video = o.optString("video_id").takeIf { it != "null" }.orEmpty()
                val next = if (finished(o)) nextEpisode(m, video) ?: return@async null else null
                JSONObject().put("_id", o.optString("content_id")).put("type", type)
                    .put("name", m?.optString("name").orEmpty()).put("poster", m?.optString("poster").orEmpty())
                    .put("removed", false).put("temp", true).put("_mtime", iso.format(java.util.Date(o.optLong("last_watched"))))
                    .put("upNext", next != null)
                    .put("state", JSONObject().put("timeOffset", if (next != null) 0 else o.optLong("position"))
                        .put("duration", if (next != null) 0 else o.optLong("duration"))
                        .put("lastWatched", iso.format(java.util.Date(o.optLong("last_watched"))))
                        .put("video_id", next ?: video))
            } }.awaitAll().filterNotNull()
        }
    }

    /** The episode after [video] in the show's details, already out; null after the last one (specials, season 0, left out) */
    private fun nextEpisode(meta: JSONObject?, video: String): String? {
        val eps = meta?.optJSONArray("videos")?.objects().orEmpty()
            .filter { it.optInt("season") > 0 && it.optString("id").isNotEmpty() }
            .sortedWith(compareBy({ it.optInt("season") }, { it.optInt("episode") }))
        val at = eps.indexOfFirst { it.optString("id") == video }.takeIf { it >= 0 } ?: return null
        val n = eps.getOrNull(at + 1) ?: return null
        val out = n.optString("released").takeIf { it.isNotEmpty() && it != "null" }?.let { parseTime(it) <= System.currentTimeMillis() } ?: true
        return n.optString("id").takeIf { out }
    }

    /**
     * Keeps a spot in the profile's Nuvio progress too, from a Stremio
     * library entry: a spot left part-way is pushed (sync_push_watch_progress), a finished or dropped one (spot 0)
     * is deleted (sync_delete_watch_progress). Keys as Nuvio writes them: the IMDb id for a film,
     * "<id>_s<season>e<episode>" for an episode.
     */
    suspend fun saveProgress(key: String, entry: JSONObject, finished: Boolean = false) {
        val st = entry.optJSONObject("state") ?: return
        val id = entry.optString("_id").takeIf { it.startsWith("tt") } ?: return
        val type = if (entry.optString("type") == "movie") "movie" else "series"
        val video = st.optString("video_id").takeIf { it.isNotEmpty() && it != "null" } ?: id
        val parts = video.split(':')
        val ep = if (type == "series" && parts.size >= 3) parts[parts.size - 2].toIntOrNull()?.let { s -> parts.last().toIntOrNull()?.let { e -> s to e } } else null
        val progressKey = ep?.let { "${id}_s${it.first}e${it.second}" } ?: id
        val params = JSONObject().put("p_profile_id", profileId(key)).put("p_origin_client_id", clientId)
        // a finished episode is kept at its end, as Nuvio keeps it: the show's next episode is Up next
        val at = if (finished && ep != null) st.optLong("duration") else st.optLong("timeOffset")
        if (at <= 0) {
            // every paused episode of the show goes, or the next older one takes the card's place
            val keys = JSONArray().put(progressKey)
            if (type == "series") try {
                val rows = JSONArray(rpc("sync_pull_watch_progress", JSONObject().put("p_profile_id", profileId(key))))
                for (i in 0 until rows.length()) rows.optJSONObject(i)?.takeIf { it.optString("content_id") == id }
                    ?.optString("progress_key")?.takeIf { it.isNotEmpty() && it != "null" && it != progressKey }?.let { keys.put(it) }
            } catch (err: Exception) { LogFile.failed("older progress read", err) }
            rpc("sync_delete_watch_progress", params.put("p_keys", keys)); return
        }
        rpc("sync_push_watch_progress", params.put("p_entries", JSONArray().put(JSONObject()
            .put("content_id", id).put("content_type", type).put("video_id", video)
            .put("season", ep?.first ?: JSONObject.NULL).put("episode", ep?.second ?: JSONObject.NULL)
            .put("position", at).put("duration", st.optLong("duration")).put("last_watched", System.currentTimeMillis())
            .put("progress_key", progressKey))))
    }

    /** "2026-12-03T05:40:00.123+00:00" to millis (Android 7 has no java.time) */
    private fun parseTime(s: String): Long = try {
        val t = s.replace(Regex("""\.\d+"""), "").replace(Regex("""Z$"""), "+00:00").replace(Regex("""([+-]\d\d):(\d\d)$"""), "$1$2")
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).parse(t)!!.time
    } catch (err: Exception) { LogFile.failed("Nuvio.parseTime", err); System.currentTimeMillis() + 10 * 60_000 } // why: an unreadable expiry is treated as soon, so the token is refreshed early
}
