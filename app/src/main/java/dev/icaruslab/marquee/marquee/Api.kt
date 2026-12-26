package dev.icaruslab.marquee.marquee

import android.content.Context
import dev.icaruslab.marquee.BuildConfig
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import timber.log.Timber

/** An installed add-on: where it lives and what it says it can do */
class Addon(val transportUrl: String, val manifest: JSONObject) {
    val base: String = transportUrl.substringBefore('?').removeSuffix("/manifest.json").removeSuffix("/")
    // (an add-on's own query, such as a configuration, stays on every call)
    private val query: String = transportUrl.substringAfter('?', "").let { if (it.isEmpty()) "" else "?$it" }
    val name: String = manifest.optString("name", manifest.optString("id"))
    val id: String = manifest.optString("id")

    /** Where sources are asked for: the add-on's stream resource, exactly as installed */
    fun streamUrl(type: String, id: String): String = url("stream", type, id)

    fun url(resource: String, type: String, id: String, extra: String = ""): String {
        val enc = URLEncoder.encode(id, "UTF-8").replace("+", "%20").replace("%3A", ":")
        val tail = if (extra.isEmpty()) "" else "/$extra"
        return "$base/$resource/$type/$enc$tail.json$query"
    }

    /** Whether it answers [resource] for this type and id (Stremio's resources, types and idPrefixes) */
    fun supports(resource: String, type: String, id: String): Boolean {
        val resources = manifest.optJSONArray("resources") ?: return false
        for (i in 0 until resources.length()) {
            val r = resources.opt(i)
            val (name, types, prefixes) = when (r) {
                is String -> Triple(r, manifest.optJSONArray("types"), manifest.optJSONArray("idPrefixes"))
                is JSONObject -> Triple(r.optString("name"), r.optJSONArray("types") ?: manifest.optJSONArray("types"), r.optJSONArray("idPrefixes") ?: manifest.optJSONArray("idPrefixes"))
                else -> continue
            }
            if (name != resource) continue
            if (types != null && !types.strings().contains(type)) continue
            if (prefixes != null && prefixes.length() > 0 && prefixes.strings().none { id.startsWith(it) }) continue
            return true
        }
        return false
    }

    /**
     * Catalogs that can list one genre, with that catalog's genre names as the add-on sends them ("Game-Show"),
     * nothing else required; one per type
     */
    fun genreCatalogs(): List<Pair<Catalog, List<String>>> {
        val list = manifest.optJSONArray("catalogs") ?: return emptyList()
        return list.objects().mapNotNull { c ->
            val extras = c.optJSONArray("extra").objects()
            val genre = extras.firstOrNull { it.optString("name") == "genre" } ?: return@mapNotNull null
            val names = genre.optJSONArray("options").strings().filter { it.isNotBlank() }
            val otherRequired = extras.any { it.optBoolean("isRequired") && it.optString("name") != "genre" }
            if (names.isEmpty() || otherRequired) null else Catalog(this, c.optString("type"), c.optString("id"), catalogName(c)) to names
        }.distinctBy { it.first.type }
    }

    /** Catalogs that can be listed with nothing asked (no required genre, search or ids) */
    fun homeCatalogs(): List<Catalog> {
        val list = manifest.optJSONArray("catalogs") ?: return emptyList()
        return list.objects().mapNotNull { c ->
            val extras = c.optJSONArray("extra").objects()
            val required = extras.any { it.optBoolean("isRequired") } || (c.optJSONArray("extraRequired")?.length() ?: 0) > 0
            if (required) null else Catalog(this, c.optString("type"), c.optString("id"), catalogName(c), displayOf(c),
                genres = extras.firstOrNull { it.optString("name") == "genre" }?.optJSONArray("options")?.let { o -> (0 until o.length()).map { o.optString(it) } }.orEmpty())
        }
    }

    /**
     * The row look a catalog asks for. Debug builds can ask it for any catalog by name ("testCatalogDisplay":
     * "ranked=Popular,tiles=Featured"), so the looks can be checked on any account.
     */
    private fun displayOf(c: JSONObject): String {
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) Prefs.text("test_catalog_display").split(',').map { it.split('=', limit = 2) }
            .firstOrNull { it.size == 2 && it[1] == catalogName(c) }?.let { return it[0] }
        return c.optString("display").takeIf { it in DISPLAYS }.orEmpty()
    }

    /** A catalog's own name; an add-on that gives none (or a JSON null, read as "null") gets its own name instead */
    private fun catalogName(c: JSONObject): String =
        c.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: name.takeIf { it.isNotBlank() && it != "null" } ?: c.optString("id")

    fun searchCatalogs(): List<Catalog> {
        val list = manifest.optJSONArray("catalogs") ?: return emptyList()
        return list.objects().mapNotNull { c ->
            val extras = c.optJSONArray("extra").objects()
            val search = extras.any { it.optString("name") == "search" } || c.optJSONArray("extraSupported")?.strings()?.contains("search") == true
            val otherRequired = extras.any { it.optBoolean("isRequired") && it.optString("name") != "search" }
            if (search && !otherRequired) Catalog(this, c.optString("type"), c.optString("id"), catalogName(c)) else null
        }
    }
}

/**
 * [display]: how the source asks its row to be drawn: "ranked" (numbered, in the order given) or "tiles" (name tiles);
 * "" lets the cards' own shape decide (docs/design.md, server/docs/extensions.md)
 */
class Catalog(val addon: Addon, val type: String, val id: String, val name: String, val display: String = "",
              /** The genres the catalog can be asked for (its "genre" extra's options), as the add-on names them */
              val genres: List<String> = emptyList(),
              /** Asked with this extra ("genre=Game-Show"), "" for the catalog's own feed; such a row is titled [name] as is */
              val extra: String = "") {
    /** This catalog asked for one of its genres, as a row of its own titled [title] */
    fun genre(genre: String, title: String) = Catalog(addon, type, id, title, display, extra = "genre=$genre")
}

/** The row looks a catalog may ask for */
val DISPLAYS = setOf("ranked", "tiles")

/** A title in a row or a search: enough to show its poster and open it */
data class Item(
    val id: String,
    val type: String,
    val name: String,
    val poster: String,
    val background: String,
    val description: String,
    val year: String,
    val progress: Float = 0f,
    val videoId: String = "",
    val subtitle: String = "",
    val rating: String = "",
    /** Continue watching: the time still to go ("7 min left", "1h 12m left"), or "" */
    val left: String = "",
    /** Continue watching: the episode's own name, when the source gave it, or "" */
    val episode: String = "",
    /** The title's original language (ISO 639-1, "hi"), when the source gave it, or "": taste ranking reads it */
    val lang: String = "",
    /** The title's genres as the source names them ("Comedy"), when it gave them: taste ranking reads them */
    val genres: List<String> = emptyList(),
) {
    companion object {
        fun from(m: JSONObject) = traced("mq.parse") { Item(
            id = m.optString("id", m.optString("imdb_id")),
            type = m.optString("type"),
            name = m.optString("name"),
            poster = m.optString("poster"),
            background = m.optString("background"),
            description = m.optString("description"),
            year = m.optString("releaseInfo", m.optString("year")),
            rating = m.optString("imdbRating").takeIf { it.isNotEmpty() && it != "null" }.orEmpty(),
            genres = m.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.optString(it) }.filter { it.isNotEmpty() } }.orEmpty(),
        ) }
    }
}

/**
 * A row of cards. A data class: [swapIn] redraws a row only when its title, cards or look changed.
 * A grid (My List's Movies and TV Shows) is a run of rows: the first shows the heading with the grid's
 * [count], the rest have no heading ([heading] false) and a title of their own only as their key.
 */
data class Row(val title: String, val items: List<Item>, val wide: Boolean = false, val kind: String = "",
               val heading: Boolean = true, val count: Int = -1, val display: String = "")

/** Stremio's account services and the add-ons' own APIs, called directly: no web page in between */
object Api {
    private const val STREMIO_API = "https://api.strem.io/api"
    /** Stremio's API; debug builds can point it at a stand-in ("testStremio", tools/screens/tests/accounts.sh) */
    private val API get() = if (dev.icaruslab.marquee.BuildConfig.DEBUG) Prefs.text("test_stremio").ifEmpty { STREMIO_API } else STREMIO_API
    private const val LINK = "https://link.stremio.com/api/v2"
    private val JSON = "application/json".toMediaType()

    /** Set up in [init] with a 64 MB disk cache, so Home, title pages and TMDB lists open from the TV first */
    var http: OkHttpClient = base().build()
        private set

    private fun base() = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)

    /**
     * How long a reply may be reused, in seconds, when the server says nothing useful: catalogs 1 h,
     * a title's details 1 day, TMDB lists and lookups 6 h. Sources, subtitles, Trakt and the account are never kept (-1);
     * anything else (0) follows what its server says.
     */
    private fun keepFor(url: okhttp3.HttpUrl): Int {
        val path = url.encodedPath
        return when {
            // the live sports add-on's catalogs change by the minute: never kept (Sports keeps them 2 min in memory)
            path.contains("/catalog/") && liveBases.any { url.toString().startsWith(it) } -> -1
            // SerioussportSync's catalogs: new events show within 10 min
            path.contains("/catalog/") && shortLived.any { url.toString().startsWith(it) } -> Sports.freshSecs()
            url.host == "api.themoviedb.org" -> 6 * 3600
            path.contains("/stream/") || path.contains("/subtitles/") -> -1
            url.host.endsWith("trakt.tv") || url.host == "api.strem.io" || url.host.endsWith("stremio.com") -> -1
            // an extension's rows and episodes change daily (the server keeps its own short cache)
            path.contains("/extensions/") && path.contains("/stremio/") -> -1
            path.contains("/meta/") && path.endsWith(".json") -> 24 * 3600
            path.contains("/catalog/") && path.endsWith(".json") -> 3600
            else -> 0
        }
    }

    /** Add-on bases whose catalogs are kept 10 min, not 1 h (Sports sets SerioussportSync's) */
    @Volatile var shortLived: Set<String> = emptySet()
    /** Add-on bases whose catalogs are never kept (Sports sets the live add-on's) */
    @Volatile var liveBases: Set<String> = emptySet()

    private val keep = okhttp3.Interceptor { chain ->
        val req = chain.request()
        val res = chain.proceed(req)
        val secs = keepFor(req.url)
        when {
            secs < 0 -> res.newBuilder().header("Cache-Control", "no-store").build()
            secs > 0 && req.method == "GET" && res.isSuccessful -> res.newBuilder().removeHeader("Pragma").removeHeader("Vary")
                .header("Cache-Control", "public, max-age=$secs").build()
            else -> res
        }
    }

    /** This TV's name as set in its system settings ("Living room TV"), else its model */
    var tvName = android.os.Build.MODEL.orEmpty()
        private set

    /**
     * Calls to marquee-server say which TV and which build they come from (X-Marquee-Client,
     * X-Marquee-Version), so the server's TV list and usage meter name each TV, and which app profile is on
     * (X-Marquee-Profile). No other host gets them.
     */
    private val ours = okhttp3.Interceptor { chain ->
        val req = chain.request()
        val server = MarqueeServer.address.takeIf { it.isNotEmpty() }?.let { MarqueeServer.normal(it).toHttpUrlOrNull()?.host }
        if (server == null || req.url.host != server) chain.proceed(req)
        else chain.proceed(req.newBuilder().header("X-Marquee-Client", tvName).header("X-Marquee-Version", BuildConfig.VERSION_NAME)
            // Settings → Profile: the server answers Trakt and extensions for this profile (none: the main one)
            // (a call that names a profile itself keeps it: the launch picker asks for each one's avatar; "" is the main one)
            .apply { when (val asked = req.header("X-Marquee-Profile")) {
                null -> Extensions.profile.takeIf { it.isNotEmpty() }?.let { header("X-Marquee-Profile", it) }
                "" -> removeHeader("X-Marquee-Profile")
                else -> header("X-Marquee-Profile", asked)
            } }.build())
    }

    private lateinit var prefs: android.content.SharedPreferences
    /** Add-on manifests as last read, by address */
    private lateinit var kept: android.content.SharedPreferences
    private val keepScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /**
     * An add-on's manifest: the copy kept on the TV answers at once and is read again in the background for next
     * time, so a profile's add-ons never wait on the slowest one; with no copy kept, read now (10 s cap). Null when it can't be read.
     */
    suspend fun manifest(url: String): JSONObject? {
        val stored = kept.getString(url, null)?.let { try { JSONObject(it) } catch (err: Exception) { LogFile.failed("Api.manifest", err); null } } // why: an unreadable value reads as the default
        val fresh = keepScope.async { try { get(url, 10_000).also { kept.edit().putString(url, it.toString()).apply() } } catch (err: Exception) { LogFile.failed("Api.manifest", err); null } } // why: offline: the kept copy is used
        return stored ?: fresh.await()
    }
    fun init(context: Context) {
        prefs = context.getSharedPreferences("marquee", Context.MODE_PRIVATE)
        kept = context.getSharedPreferences("manifests", Context.MODE_PRIVATE)
        assets = context.applicationContext.assets
        val named = try { android.provider.Settings.Global.getString(context.contentResolver, "device_name") } catch (err: Exception) { LogFile.failed("Api.init", err); null } // why: an unreadable value reads as the default
        // headers carry printable ASCII only
        tvName = (named ?: tvName).filter { it in ' '..'~' }.trim().take(40).ifEmpty { "Marquee TV" }
        http = base().cache(okhttp3.Cache(java.io.File(context.cacheDir, "http"), 64L * 1024 * 1024))
            .addInterceptor(ours).addInterceptor(MarqueeServer.auth).addNetworkInterceptor(keep).build()
    }

    var authKey: String?
        get() = prefs.getString("authKey", null)
        set(v) { prefs.edit().putString("authKey", v).apply() }

    /**
     * One add-on answer, fetched and turned into what the page shows off the main thread, so the main thread only
     * draws (AGENTS.md, "Smooth lists"). Every add-on call goes through here; [parse] never touches a view.
     */
    suspend fun <T> read(url: String, timeoutMs: Long = 0, fresh: Boolean = false, kept: Boolean = false, parse: (JSONObject) -> T): T = withContext(Dispatchers.Default) { parse(get(url, timeoutMs, fresh, kept)) }

    /** The raw answer; pages call [read], which also parses it off the main thread */
    suspend fun get(url: String, timeoutMs: Long = 0, fresh: Boolean = false, kept: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        if (preview && url.startsWith(PREVIEW_HOST)) return@withContext previewReply(url)
        val client = if (timeoutMs > 0) http.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build() else http
        // fresh: skip the copy kept on the TV (a title's details are kept a day) and ask the add-on again
        val req = Request.Builder().url(url).header("User-Agent", "Marquee").apply { if (fresh) cacheControl(okhttp3.CacheControl.FORCE_NETWORK) }
            // kept: only the copy on the TV, however old
            .apply { if (kept) cacheControl(okhttp3.CacheControl.FORCE_CACHE) }.build()
        client.newCall(req).execute().use { r ->
            // a title's details: which add-on answered and whether the TV's copy did, so an empty page can be traced (host only, never the path)
            if (url.contains("/meta/")) Timber.tag("MarqueeMeta").i("answer from ${req.url.host}: ${if (r.cacheResponse != null && r.networkResponse == null) "kept copy" else "network"}, ${r.code}")
            if (!r.isSuccessful) throw ApiError("${r.code} from ${req.url.host}", r.code)
            JSONObject(r.body!!.string())
        }
    }

    private suspend fun post(method: String, body: JSONObject): Any = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$API/$method").post(body.toString().toRequestBody(JSON)).build()
        http.newCall(req).execute().use { r ->
            val json = JSONObject(r.body?.string() ?: "{}")
            json.optJSONObject("error")?.let { e ->
                if (e.optInt("code") == 1) authKey = null // the session is gone: sign in again
                throw ApiError(e.optString("message", "Stremio refused"), 400)
            }
            json.opt("result") ?: throw ApiError("no answer from Stremio")
        }
    }

    // ---- Sign in with a phone (Stremio's link codes) ----
    class Link(val code: String, val link: String)

    suspend fun linkCreate(): Link {
        val r = get("$LINK/create?type=Create").optJSONObject("result") ?: throw ApiError("no code")
        return Link(r.optString("code"), r.optString("link"))
    }

    /** The account's key once the code is approved, else null */
    suspend fun linkRead(code: String): String? = try {
        get("$LINK/read?type=Read&code=${URLEncoder.encode(code, "UTF-8")}").optJSONObject("result")?.optString("authKey")?.ifEmpty { null }
    } catch (err: Exception) { LogFile.failed("Api.linkRead", err); null } // why: no answer leaves this part out; the screen shows what it has

    // ---- The account ----
    /** The emulator screen test (debug builds only) runs signed out on Stremio's public add-ons */
    // The public add-ons need an account of their own to play, so the test's sources come from
    // two sample add-ons kept in the debug build's assets (app/src/debug/assets/preview): every card style shows
    private const val PREVIEW_HOST = "https://preview.marquee.invalid/"
    private val PREVIEW_ADDONS = listOf("https://v3-cinemeta.strem.io/manifest.json", "${PREVIEW_HOST}addon-a/manifest.json", "${PREVIEW_HOST}addon-b/manifest.json")
    private lateinit var assets: android.content.res.AssetManager

    /** A sample add-on's reply, from the debug build's assets */
    private fun previewReply(url: String): JSONObject {
        val path = url.removePrefix(PREVIEW_HOST)
        val addon = path.substringBefore('/')
        val file = if (path.endsWith("manifest.json")) "manifest" else "stream"
        return JSONObject(assets.open("preview/$addon-$file.json").bufferedReader().use { it.readText() })
    }
    /** A sample file from the debug build's assets (TMDB answers for Discover in the emulator) */
    fun previewAsset(name: String): JSONObject? = try { JSONObject(assets.open("preview/$name").bufferedReader().use { it.readText() }) } catch (err: Exception) { LogFile.failed("Api.previewAsset", err); null } // why: an unreadable value reads as the default
    val preview get() = dev.icaruslab.marquee.BuildConfig.DEBUG && authKey == null && !Nuvio.signedIn

    /** Signed in to Stremio or to a Nuvio account: either gives the app its add-ons */
    val signedIn get() = authKey != null || Nuvio.signedIn

    // ---- The Stremio account's own profiles (a paid Stremio feature: one account, several profiles) ----
    /** One profile of the Stremio account: [key] is what this TV and the server call it ("stremio" or "" for the account's own). */
    class StremioProfile(val id: String, val key: String, val name: String, val master: Boolean, val pin: Boolean)

    /** The account's profiles as last read, its own first; empty for an account with one profile. */
    val stremioProfiles: List<StremioProfile>
        get() {
            val a = try { JSONArray(Prefs.text("stremio_profiles").ifEmpty { "[]" }) } catch (err: Exception) { LogFile.failed("Api.previewAsset", err); JSONArray() } // why: an unreadable value reads as the default
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
                StremioProfile(it.optString("id"), it.optString("key"), it.optString("name"), it.optBoolean("master"), it.optBoolean("pin"))
            }
        }

    /** The signed-in sub-profile this TV is on, if its current profile is one (never the account's own profile). */
    private fun subProfile(): StremioProfile? = stremioProfiles.firstOrNull { !it.master && it.key == Extensions.profile }

    /** Reads the account's profiles from Stremio (getUser) and keeps them; an answer with no profiles clears them. */
    suspend fun pullStremioProfiles() {
        val key = authKey ?: return
        val user = try { post("getUser", JSONObject().put("authKey", key)) as? JSONObject } catch (err: Exception) { LogFile.failed("Api.pullStremioProfiles", err); null } ?: return // why: an unreadable value reads as the default
        val map = (user.optJSONObject("premiumPrefs") ?: user.optJSONObject("premium_prefs"))?.let { it.optJSONObject("userProfiles") ?: it.optJSONObject("user_profiles") }
        val own = user.optString("_id")
        val out = JSONArray()
        if (map != null && map.length() > 1) {
            val ids = map.keys().asSequence().toList().sortedBy { if (it == own) 0 else 1 }
            val used = mutableSetOf<String>()
            for (id in ids) {
                val o = map.optJSONObject(id) ?: continue
                val name = o.optString("name").ifEmpty { "Stremio" }
                val master = id == own
                var k = if (master) (if (Nuvio.signedIn) Extensions.STREMIO else "") else Extensions.profileName("stremio-$name").ifEmpty { "stremio-" + id.takeLast(6) }
                while (!used.add(k)) k = (k + "-2").take(32)
                out.put(JSONObject().put("id", id).put("key", k).put("name", name).put("master", master).put("pin", o.optBoolean("hasPin")))
            }
        }
        Prefs.setTextQuiet("stremio_profiles", out.toString())
    }

    /** The key this profile's library is read with: the account's, or a sub-profile's own (null: not available). */
    private suspend fun libraryKey(): String? {
        val sub = subProfile() ?: return authKey
        Prefs.text("stremio_sub_${sub.id}").ifEmpty { null }?.let { return it }
        val master = authKey ?: return null
        val r = try { post("premiumPrefs/authenticateProfile", JSONObject().put("authKey", master).put("profileId", sub.id).put("pin", "")) } catch (err: Exception) { LogFile.failed("Api.libraryKey", err); return null } // why: an unreadable value reads as the default
        val k = ((r as? JSONObject)?.optString("authKey") ?: (r as? String)).orEmpty().ifEmpty { null } ?: return null
        Prefs.setTextQuiet("stremio_sub_${sub.id}", k)
        return k
    }

    /** A sub-profile's own add-ons (the account's master key reads every sub-profile's) */
    private suspend fun subAddons(sub: StremioProfile, master: String): List<Addon> {
        val r = post("premiumPrefs/getProfilesAddons", JSONObject().put("authKey", master)) as? JSONObject ?: return emptyList()
        val list = r.optJSONObject("profiles")?.optJSONObject(sub.id)?.optJSONArray("addons") ?: return emptyList()
        return list.objects().mapNotNull { a ->
            val url = a.optString("transportUrl")
            val manifest = a.optJSONObject("manifest") ?: return@mapNotNull null
            if (url.startsWith("http")) Addon(url, manifest) else null
        }
    }

    suspend fun addons(): List<Addon> {
        if (preview) return PREVIEW_ADDONS.mapNotNull { u -> try { Addon(u, get(u)) } catch (err: Exception) { LogFile.failed("Api.addons", err); null } } // why: no answer leaves this part out; the screen shows what it has
            .also { if (LogFile.debugLogging) Timber.tag("MarqueeNuvio").d("addons stremio: ${it.joinToString(",") { a -> a.name }}") } + Extensions.addons()
        // a Nuvio profile has its own add-ons, in the account's order; the Stremio profile has the Stremio account's
        if (!Extensions.isStremio(Extensions.profile)) return Nuvio.addons(Extensions.profile) + Extensions.addons()
        val key = authKey ?: throw ApiError("signed out")
        subProfile()?.let { sub ->
            return (subAddons(sub, key) + Extensions.addons())
                .also { if (LogFile.debugLogging) Timber.tag("MarqueeNuvio").d("addons stremio: ${it.joinToString(",") { a -> a.name }}") }
        }
        val result = post("addonCollectionGet", JSONObject().put("type", "AddonCollectionGet").put("authKey", key).put("update", true)) as JSONObject
        return result.optJSONArray("addons").objects().mapNotNull { a ->
            val url = a.optString("transportUrl")
            val manifest = a.optJSONObject("manifest") ?: return@mapNotNull null
            if (url.startsWith("http")) Addon(url, manifest) else null
        }.also { if (LogFile.debugLogging) Timber.tag("MarqueeNuvio").d("addons stremio: ${it.joinToString(",") { a -> a.name }}") } + Extensions.addons()
    }

    suspend fun library(): List<JSONObject> {
        if (BuildConfig.DEBUG && preview) { TestSeed.slow(); return TestSeed.library() }
        if (authKey == null && Nuvio.signedIn) return emptyList()
        val key = libraryKey() ?: return emptyList()
        val result = post("datastoreGet", JSONObject().put("authKey", key).put("collection", "libraryItem").put("ids", JSONArray()).put("all", true))
        return (result as? JSONArray).objects()
    }

    /** One title's entry in the account's library, or null */
    suspend fun libraryEntry(id: String): JSONObject? {
        val key = libraryKey() ?: return null
        val result = post("datastoreGet", JSONObject().put("authKey", key).put("collection", "libraryItem").put("ids", JSONArray().put(id)).put("all", false))
        return (result as? JSONArray).objects().firstOrNull { it.optString("_id") == id }
    }

    // one write at a time, in the order asked: each puts a whole entry, so a late older one would undo a newer
    private val libraryWrites = kotlinx.coroutines.sync.Mutex()

    suspend fun libraryPut(item: JSONObject) = libraryWrites.withLock {
        val key = libraryKey() ?: return@withLock
        // a Marquee server extension's title never goes to the Stremio account
        if (Extensions.ownsId(item.optString("_id"))) return@withLock
        post("datastorePut", JSONObject().put("authKey", key).put("collection", "libraryItem").put("changes", JSONArray().put(item)))
        Unit
    }

    fun now(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    /** A library entry as Stremio keeps it: the existing one updated, or a new one */
    fun libraryItem(existing: JSONObject?, meta: Item): JSONObject {
        val now = now()
        val item = existing?.let { JSONObject(it.toString()) } ?: JSONObject()
            .put("_id", meta.id)
            .put("name", meta.name)
            .put("type", meta.type)
            .put("poster", meta.poster)
            .put("posterShape", "poster")
            .put("removed", false)
            .put("temp", true)
            .put("_ctime", now)
            .put("behaviorHints", JSONObject().put("defaultVideoId", JSONObject.NULL).put("featuredVideoId", JSONObject.NULL).put("hasScheduledVideos", false))
        if (item.optJSONObject("state") == null) item.put("state", JSONObject()
            .put("lastWatched", JSONObject.NULL).put("timeWatched", 0).put("timeOffset", 0).put("overallTimeWatched", 0)
            .put("timesWatched", 0).put("flaggedWatched", 0).put("duration", 0).put("video_id", JSONObject.NULL)
            .put("watched", JSONObject.NULL).put("noNotif", false))
        item.put("_mtime", now)
        return item
    }
}

class ApiError(message: String, val code: Int = 0) : Exception(message)

/**
 * A module's work for a page (TMDB, Collections): fetching, parsing and turning answers into cards all run here,
 * off the main thread; the page gets finished results (AGENTS.md, "Smooth lists")
 */
suspend fun <T> offMain(block: suspend kotlinx.coroutines.CoroutineScope.() -> T): T = withContext(Dispatchers.Default, block)

fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? String }
