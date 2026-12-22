package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Your own Jellyfin, as a source beside the add-ons and as rows on Home. (The object keeps its old name and
 * its "emby_*" settings, so a TV signed in before stays signed in; Emby itself is retired and no longer signs in.)
 * Jellyfin 12 takes only the "Authorization: MediaBrowser …" header and an ApiKey parameter.
 * Titles are matched by IMDb id: Emby's movies and shows are read once (id and IMDb id only) and kept
 * for a while; a title page then asks Emby for that one item's files.
 * The sign-in token is kept on the TV (the "marquee" preferences) and, with a Nuvio account, in that profile's
 * media servers on the account, as Nuvio's own app keeps them (NuvioSync), so the account's other TVs sign in too.
 */
object Emby {
    const val ADDON_ID = "marquee.emby"
    /** Our own server in the full build; the Play build starts with none */

    /** The library's sources carry this add-on, so the ranking, cards and filters treat them like any other.
     *  Named after the server it really is (Jellyfin or Emby), which the source card and the stats show. */
    val addon get() = Addon("emby://local", JSONObject().put("id", ADDON_ID).put("name", serverName))

    private val JSON = "application/json".toMediaType()
    private val http by lazy { Api.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    // ---- What's kept on the TV ----
    var server: String
        get() = Prefs.text("emby_server")
        set(v) = Prefs.setText("emby_server", v)
    private var token: String
        get() = Prefs.text("emby_token")
        set(v) = Prefs.setText("emby_token", v)
    private var userId: String
        get() = Prefs.text("emby_user_id")
        set(v) = Prefs.setText("emby_user_id", v)
    var userName: String
        get() = Prefs.text("emby_user_name")
        private set(v) = Prefs.setText("emby_user_name", v)
    private val deviceId: String
        get() = Prefs.text("emby_device").ifEmpty { UUID.randomUUID().toString().also { Prefs.setText("emby_device", it) } }

    /** "jellyfin" once signed in to one; a TV still signed in to Emby (retired) counts as signed out */
    private var kind: String
        get() = Prefs.text("emby_kind")
        set(v) = Prefs.setText("emby_kind", v)
    /** What the server is called on screen */
    const val serverName = "Jellyfin"

    val signedIn get() = Prefs.ready && token.isNotEmpty() && userId.isNotEmpty() && kind == "jellyfin"

    private fun authParams(tok: String = token): String =
        "Client=\"Marquee\", Device=\"Android TV\", DeviceId=\"$deviceId\", Version=\"1\"" +
            (if (tok.isNotEmpty()) ", Token=\"$tok\"" else "")

    /** [base] and [tok]: another server than the one signed in to, without its token (Quick Connect before it is approved) */
    private suspend fun call(path: String, body: JSONObject? = null, base: String = server, tok: String = token): Any = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(base.trimEnd('/') + path).header("Accept", "application/json")
        b.header("Authorization", "MediaBrowser " + authParams(tok))
        if (body != null) b.post(body.toString().toRequestBody(JSON))
        http.newCall(b.build()).execute().use { r ->
            if (r.code == 401) throw ApiError(if (path.startsWith("/Users/AuthenticateByName")) "wrong user name or password" else "sign in again in Settings")
            if (!r.isSuccessful) throw ApiError("answered ${r.code}")
            val text = r.body?.string().orEmpty().trim()
            if (text.startsWith("[")) org.json.JSONArray(text) else JSONObject(text.ifEmpty { "{}" })
        }
    }

    private suspend fun obj(path: String) = call(path) as? JSONObject ?: JSONObject()

    /** Signs in with the server's user name and password; only the token it gives back is kept */
    suspend fun signIn(serverUrl: String, user: String, password: String) {
        val clean = serverUrl.trim().trimEnd('/').let { if (it.startsWith("http")) it else "http://$it" }
        server = clean
        token = ""
        userId = ""
        kind = ""
        // answered without a sign-in; only Jellyfin names itself in ProductName (Emby is retired)
        val info = try { obj("/System/Info/Public") } catch (err: Exception) { LogFile.failed("Emby.signIn", err); JSONObject() } // why: an unreadable value reads as the default
        if (info.length() > 0 && !info.optString("ProductName").contains("jellyfin", true)) throw ApiError("that isn't a Jellyfin server")
        val r = call("/Users/AuthenticateByName", JSONObject().put("Username", user).put("Pw", password)) as JSONObject
        keepSession(r, user)
    }

    /** The session a sign-in gave back (its token and user), kept on the TV */
    private fun keepSession(r: JSONObject, typed: String = "", base: String = server) {
        val t = r.optString("AccessToken")
        val u = r.optJSONObject("User")
        if (t.isEmpty() || u == null) throw ApiError("$serverName gave no session")
        server = base
        token = t
        userId = u.optString("Id")
        userName = u.optString("Name", typed)
        kind = "jellyfin"
        fromNuvio = ""
    }

    // ---- Quick Connect: a code approved on a phone signed in to Jellyfin ----
    /** [server]: where the code was asked for (this TV's sign-in changes only once the code is approved) */
    class QuickCode(val code: String, val secret: String, val server: String)

    /** Asks [serverUrl] for a Quick Connect code (the server must have Quick Connect on) */
    suspend fun quickConnectStart(serverUrl: String): QuickCode {
        val base = serverUrl.trim().trimEnd('/').let { if (it.startsWith("http")) it else "http://$it" }
        val info = try { call("/System/Info/Public", base = base, tok = "") as? JSONObject ?: JSONObject() } catch (err: Exception) { LogFile.failed("Emby.quickConnectStart", err); JSONObject() } // why: an unreadable value reads as the default
        if (info.length() > 0 && !info.optString("ProductName").contains("jellyfin", true)) throw ApiError("that isn't a Jellyfin server")
        // a server with Quick Connect off refuses the code
        val r = try { call("/QuickConnect/Initiate", JSONObject(), base, "") as JSONObject } catch (e: ApiError) {
            throw ApiError("Quick Connect didn't start: turn it on in Jellyfin's Dashboard")
        }
        val code = r.optString("Code")
        val secret = r.optString("Secret")
        if (code.isEmpty() || secret.isEmpty()) throw ApiError("$serverName gave no code")
        return QuickCode(code, secret, base)
    }

    /** "pending" until the code is approved, then "done" once signed in; anything else: the code ran out */
    suspend fun quickConnectPoll(q: QuickCode): String = try {
        val r = call("/QuickConnect/Connect?secret=" + URLEncoder.encode(q.secret, "UTF-8"), base = q.server, tok = "") as? JSONObject ?: JSONObject()
        if (!r.optBoolean("Authenticated")) "pending"
        else {
            keepSession(call("/Users/AuthenticateWithQuickConnect", JSONObject().put("Secret", q.secret), q.server, "") as JSONObject, base = q.server)
            "done"
        }
    } catch (e: Exception) { "expired" }

    // ---- Shared through the Nuvio account (NuvioSync) ----
    /** The Nuvio profile this sign-in came from ("" when it was made on this TV) */
    var fromNuvio: String
        get() = Prefs.text("emby_from_nuvio")
        private set(v) = Prefs.setText("emby_from_nuvio", v)

    /** This TV's sign-in as Nuvio keeps a media server (its "jellyfin" entry), or null when signed out */
    suspend fun synced(): JSONObject? {
        if (!signedIn) return null
        val info = try { obj("/System/Info/Public") } catch (err: Exception) { LogFile.failed("Emby.synced", err); JSONObject() } // why: an unreadable value reads as the default
        val views = try { obj("/Users/$userId/Views").optJSONArray("Items") } catch (err: Exception) { LogFile.failed("Emby.synced", err); null } ?: org.json.JSONArray() // why: an unreadable value reads as the default
        val libs = org.json.JSONArray()
        for (i in 0 until views.length()) {
            val v = views.optJSONObject(i) ?: continue
            val kind = when (v.optString("CollectionType")) { "movies" -> "movie"; "tvshows" -> "series"; "boxsets" -> "collection"; "" -> "mixed"; else -> null } ?: continue
            libs.put(JSONObject().put("id", v.optString("Id")).put("name", v.optString("Name")).put("kind", kind).put("selected", true))
        }
        return JSONObject().put("id", UUID.randomUUID().toString()).put("provider_id", "jellyfin")
            .put("name", info.optString("ServerName").ifEmpty { serverName }).put("address", server.trimEnd('/'))
            .put("remote_server_id", info.optString("Id")).put("remote_user_id", userId).put("user_name", userName)
            .put("token", token).put("libraries", libs).put("enabled", true)
            .put("use_catalog_metadata", false).put("import_watch_state", JSONObject.NULL)
    }

    /** Uses a Jellyfin sign-in kept by the Nuvio profile [profile] */
    fun useSynced(s: JSONObject, profile: String) {
        server = s.optString("address").trimEnd('/')
        token = s.optString("token")
        userId = s.optString("remote_user_id")
        userName = s.optString("user_name")
        kind = "jellyfin"
        fromNuvio = profile.ifEmpty { "main" }
    }

    /** Whether this TV was signed out of that sign-in by hand */
    fun declined(s: JSONObject) = s.optString("token") == Prefs.text("emby_declined")

    /** Whether this TV uses that same sign-in already */
    fun same(s: JSONObject) = signedIn && token == s.optString("token") && server.trimEnd('/') == s.optString("address").trimEnd('/')

    fun signOut() {
        // a sign-in the Nuvio account brought stays signed out on this TV (NuvioSync skips it)
        if (fromNuvio.isNotEmpty()) Prefs.setText("emby_declined", token)
        fromNuvio = ""
        token = ""
        userId = ""
        userName = ""
    }

    /**
     * Jellyfin's own push: calls [changed] whenever the library changes (its "LibraryChanged" message, at
     * /socket), until the returned handle is closed.
     */
    fun watchLibrary(changed: () -> Unit): java.io.Closeable? {
        if (!signedIn) return null
        val base = server.trimEnd('/').replaceFirst(Regex("^http"), "ws")
        // Jellyfin 12 takes the token only as ApiKey (api_key is refused with legacy sign-in off)
        val query = "?ApiKey=" + URLEncoder.encode(token, "UTF-8") + "&deviceId=" + URLEncoder.encode(deviceId, "UTF-8")
        val socketClient = http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(30, TimeUnit.SECONDS).build()
        var current: okhttp3.WebSocket? = null
        var closed = false
        fun open(path: String) {
            if (closed) return
            current = socketClient.newWebSocket(Request.Builder().url(base + path + query).build(), object : okhttp3.WebSocketListener() {
                override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                    val type = try { JSONObject(text).optString("MessageType") } catch (err: Exception) { LogFile.failed("Emby.onMessage", err); "" } // why: an unreadable value reads as the default
                    when (type) {
                        "LibraryChanged" -> changed()
                        // Jellyfin closes a socket that never says it's alive
                        "ForceKeepAlive", "KeepAlive" -> webSocket.send("{\"MessageType\":\"KeepAlive\"}")
                    }
                }
                override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {}
            })
        }
        open("/socket")
        return java.io.Closeable { closed = true; current?.close(1000, null) }
    }

    // ---- IMDb id to Emby items ----
    private fun imdbOf(o: JSONObject): String {
        val ids = o.optJSONObject("ProviderIds") ?: return ""
        for (k in ids.keys()) if (k.equals("imdb", true)) return ids.optString(k).trim()
        return ""
    }

    /**
     * The files Emby has for this title (a movie's id, or an episode's "tt…:season:episode"), as sources.
     * Empty when signed out or when Emby doesn't have it; throws when Emby can't be reached.
     */
    suspend fun sources(item: Item, videoId: String): List<Source> {
        return itemIds(item, videoId).flatMap { id ->
            val one = obj("/Users/$userId/Items/$id?Fields=MediaSources,Path")
            one.optJSONArray("MediaSources").objects().map { source(id, one, it) }
        }
    }

    /**
     * The server's own item ids for a movie ("tt…") or an episode ("tt…:season:episode"); empty when it doesn't have it.
     * Asked per title when it opens, never by reading the whole library: Jellyfin 12 has no
     * IMDb filter (AnyProviderIdEquals is ignored, a "tt…" search finds nothing), so it searches the title's name
     * and keeps only the hits whose IMDb id matches.
     */
    private suspend fun itemIds(item: Item, videoId: String): List<String> {
        if (!signedIn || !videoId.startsWith("tt") || item.name.isBlank()) return emptyList()
        val parts = videoId.split(':')
        val series = item.type == "series"
        val kind = if (series) "Series" else "Movie"
        val found = obj("/Users/$userId/Items?Recursive=true&IncludeItemTypes=$kind&SearchTerm=" +
            URLEncoder.encode(item.name, "UTF-8") + "&Fields=ProviderIds&EnableImages=false&EnableUserData=false")
            .optJSONArray("Items").objects().filter { imdbOf(it) == parts[0] }.map { it.optString("Id") }
        if (!series) return found
        if (parts.size < 3) return emptyList()
        val season = parts[parts.size - 2].toIntOrNull() ?: return emptyList()
        val episode = parts.last().toIntOrNull() ?: return emptyList()
        return found.flatMap { s ->
            obj("/Shows/$s/Episodes?UserId=$userId&EnableImages=false&EnableUserData=false").optJSONArray("Items").objects()
                .filter { it.optInt("ParentIndexNumber", -1) == season && it.optInt("IndexNumber", -1) == episode }
                .map { it.optString("Id") }
        }
    }

    /**
     * A sports replay's library copy, by name: the download extension says the replay has its file, and Jellyfin lists it
     * under the extension's title or the file's own name. Found by name (the whole library is never read), then kept only
     * when Jellyfin's name or the file's name is that name. [names] are the names Jellyfin may have given it.
     */
    suspend fun byNames(names: List<String>): List<Source> {
        if (!signedIn) return emptyList()
        fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        val want = names.map { norm(it) }.filter { it.isNotEmpty() }.toSet()
        for (name in names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            val hits = obj("/Users/$userId/Items?Recursive=true&IncludeItemTypes=Episode,Movie&SearchTerm=" +
                URLEncoder.encode(name, "UTF-8") + "&Fields=Path,MediaSources&EnableImages=false&EnableUserData=false")
                .optJSONArray("Items").objects().filter { h ->
                    norm(h.optString("Name")) in want || norm(h.optString("Path").substringAfterLast('/').substringBeforeLast('.')) in want
                }
            if (hits.isNotEmpty()) return hits.flatMap { one ->
                val id = one.optString("Id")
                val full = if (one.has("MediaSources")) one else obj("/Users/$userId/Items/$id?Fields=MediaSources,Path")
                full.optJSONArray("MediaSources").objects().map { source(id, full, it) }
            }
        }
        return emptyList()
    }

    /** Marks a movie or an episode played on the server, so its own Continue watching drops it too. Quiet when it isn't there */
    suspend fun markPlayed(item: Item, videoId: String) {
        try { for (id in itemIds(item, videoId)) call("/Users/$userId/PlayedItems/$id", JSONObject()) } catch (err: Exception) { LogFile.failed("media server watched mark", err) }
    }

    /** One Emby file as a source: its streams written out the way add-ons describe theirs, so the same ranking reads it */
    private fun source(itemId: String, item: JSONObject, ms: JSONObject): Source {
        val streams = ms.optJSONArray("MediaStreams").objects()
        val video = streams.firstOrNull { it.optString("Type") == "Video" }
        val audios = streams.filter { it.optString("Type") == "Audio" }
        val audio = audios.firstOrNull { it.optBoolean("IsDefault") } ?: audios.firstOrNull()
        val width = video?.optInt("Width") ?: 0
        val height = video?.optInt("Height") ?: 0
        val res = when { width >= 3200 || height >= 2000 -> "2160p"; width >= 1800 || height >= 1000 -> "1080p"; width >= 1200 || height >= 700 -> "720p"; width > 0 -> "480p"; else -> "" }
        // Emby: ExtendedVideoType / …SubTypeDescription; Jellyfin: VideoRangeType (DOVIWithHDR10, HDR10Plus…) and VideoDoViTitle
        val range = listOf(video?.optString("VideoRange"), video?.optString("ExtendedVideoType"), video?.optString("ExtendedVideoSubTypeDescription"),
            video?.optString("VideoRangeType"), video?.optString("VideoDoViTitle"), video?.optString("DisplayTitle"))
            .filterNotNull().joinToString(" ")
        val picture = when {
            Regex("""dolby ?vision|\bdovi""", RegexOption.IGNORE_CASE).containsMatchIn(range) -> "Dolby Vision"
            Regex("""hdr10\+|hdr10plus""", RegexOption.IGNORE_CASE).containsMatchIn(range) -> "HDR10+"
            Regex("""hdr|hlg""", RegexOption.IGNORE_CASE).containsMatchIn(range) -> "HDR"
            else -> ""
        }
        val path = ms.optString("Path").ifEmpty { item.optString("Path") }
        val fileName = path.substringAfterLast('/').substringAfterLast('\\')
        val sound = audio?.let { listOf(it.optString("DisplayTitle"), it.optString("Codec"), it.optString("Profile")).joinToString(" ") }.orEmpty()
        val size = ms.optLong("Size").takeIf { it > 0 }?.let { "%.2f GB".format(it / 1e9) }.orEmpty()
        val container = ms.optString("Container").substringBefore(',').ifEmpty { fileName.substringAfterLast('.', "mkv") }
        val url = server.trimEnd('/') + "/Videos/$itemId/stream.$container?Static=true&MediaSourceId=" +
            URLEncoder.encode(ms.optString("Id"), "UTF-8") + "&ApiKey=" + URLEncoder.encode(token, "UTF-8")
        val label = ms.optString("Name").takeIf { it.isNotEmpty() && ms.optString("Name") != item.optString("Name") }
        val json = JSONObject()
            .put("url", url)
            .put("name", serverName)
            .put("title", listOfNotNull(label, fileName, listOf(res, picture, sound, size).filter { it.isNotBlank() }.joinToString(" ")).joinToString("\n"))
            .put("behaviorHints", JSONObject().put("filename", fileName.ifEmpty { "emby/$itemId/${ms.optString("Id")}" }))
        return Source(addon, json)
    }

    // ---- Rows on Home ----
    private fun image(id: String, kind: String, tag: String, height: Int) =
        if (tag.isEmpty()) "" else "${server.trimEnd('/')}/Items/$id/Images/$kind?maxHeight=$height&quality=90&tag=$tag"

    private fun item(o: JSONObject): Item? {
        val imdb = imdbOf(o).takeIf { it.startsWith("tt") } ?: return null
        val id = o.optString("Id")
        val poster = image(id, "Primary", o.optJSONObject("ImageTags")?.optString("Primary").orEmpty(), 450)
        if (poster.isEmpty()) return null
        val backdrop = o.optJSONArray("BackdropImageTags")?.optString(0).orEmpty()
        return Item(
            id = imdb,
            type = if (o.optString("Type") == "Series") "series" else "movie",
            name = o.optString("Name"),
            poster = poster,
            background = image(id, "Backdrop/0", backdrop, 1080),
            description = o.optString("Overview"),
            year = o.optInt("ProductionYear").takeIf { it > 0 }?.toString().orEmpty(),
        )
    }

    /** Home's "Recently added": movies and shows newest first, in turn; only titles Marquee can open (with an IMDb id) */
    suspend fun rows(): List<Row> {
        if (!signedIn) return emptyList()
        val fields = "Fields=ProviderIds,Overview,ProductionYear&ImageTypeLimit=1&EnableUserData=false&Recursive=true&Limit=20"
        val movies = obj("/Users/$userId/Items?IncludeItemTypes=Movie&SortBy=DateCreated&SortOrder=Descending&$fields").optJSONArray("Items").objects().mapNotNull(::item)
        val shows = obj("/Users/$userId/Items?IncludeItemTypes=Series&SortBy=DateLastContentAdded&SortOrder=Descending&$fields").optJSONArray("Items").objects().mapNotNull(::item)
        val both = (0 until maxOf(movies.size, shows.size)).flatMap { i -> listOfNotNull(movies.getOrNull(i), shows.getOrNull(i)) }
        return listOfNotNull(both.takeIf { it.isNotEmpty() }?.let { Row(RECENT, it, kind = "jellyfin") })
    }

    const val RECENT = "$serverName · Recently added"
}
