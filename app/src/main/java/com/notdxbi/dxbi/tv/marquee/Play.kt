package com.notdxbi.dxbi.tv.marquee

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.notdxbi.dxbi.tv.PlaybackBus
import com.notdxbi.dxbi.tv.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import coil3.request.allowHardware
import coil3.request.allowRgb565
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import okio.Path.Companion.toPath

class MarqueeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Api.init(this)
        Play.init(this)
        Prefs.init(this)
        Omdb.init(this)
        Tmdb.init(this)
        DoneWatch.init(this)
        WatchNext.init(this)
        PlaybackBus.listener = Play
        // posters: a quarter of memory (32 MB on Android 9 and older), 256 MB on disk, fetched
        // through the same client. On Android 10 and newer images are hardware bitmaps.
        // Android 9 and older get plain bitmaps, 16-bit where the picture has no transparency. Android 9 makes a
        // hardware bitmap by uploading it through the render thread's OpenGL context. On the Fire TV Cube
        // (Fire OS 7, Mali GPU) that upload failed with GL_OUT_OF_MEMORY on Search's first frame of results,
        // with 120 MB of CMA still free, and hwui ends the app on that error (glGenTextures
        // GL_OUT_OF_MEMORY, every search, 2026-11-28). Measured there with plain bitmaps: no crash, 95 to 198 MB PSS.
        coil3.SingletonImageLoader.setSafe { ctx ->
            coil3.ImageLoader.Builder(ctx)
                .memoryCache {
                    coil3.memory.MemoryCache.Builder().run {
                        if (android.os.Build.VERSION.SDK_INT < 29) maxSizeBytes(32L * 1024 * 1024) else maxSizePercent(ctx, 0.25)
                    }.build()
                }
                .diskCache { coil3.disk.DiskCache.Builder().directory(java.io.File(ctx.cacheDir, "images").absolutePath.toPath()).maxSizeBytes(256L * 1024 * 1024).build() }
                .components { add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { Api.http })) }
                .run { if (android.os.Build.VERSION.SDK_INT < 29) allowHardware(false).allowRgb565(true) else this }
                .build()
        }
    }
}

/** Playing a source: in the built-in player (watch progress saved to Stremio), or in VLC */
object Play : PlaybackBus.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var playing: Item? = null
    private var playingVideo: String = ""
    /** The cut of the source playing (WatchState.cut), so each cut keeps its own spot */
    private var playingCut: String = ""

    /** The account's library, kept for progress and the watchlist */
    var library: MutableMap<String, JSONObject> = mutableMapOf()

    /** The episode after the one playing, for autoplay */
    class Next(val videoId: String, val label: String, val thumbnail: String)
    private var next: Next? = null
    /** The episode after the one playing, autoplay or not: the home screen's Next card once this one is finished */
    private var nextUp: Next? = null
    /** Episodes started by the countdown in a row, with no button pressed: Settings → Stop after */
    private var autoInARow = 0
    private lateinit var app: Application

    fun init(application: Application) { app = application }

    suspend fun start(context: android.content.Context, item: Item, videoId: String, episodeLabel: String, source: Source, addons: List<Addon>, resumeMs: Long, next: Next? = null, auto: Boolean = false) {
        if (source.url.isEmpty()) { Toast.makeText(context, "This source has no link to play", Toast.LENGTH_SHORT).show(); return }
        if (!auto) autoInARow = 0
        // Resume picks this source again next time (a newer pick replaces it)
        Prefs.setText("last_source:$videoId", source.key)
        // no add-on subtitles up front (Bikram, 2026-11-27): the file's own tracks play, and the subtitle
        // menu's "Find subtitles…" asks the add-ons (OpenSubtitles) only when he wants one
        val subtitles = JSONArray()
        val stream = JSONObject()
            .put("url", source.url)
            .put("title", item.name)
            .put("episode", episodeLabel)
            .put("subtitle", listOf(episodeLabel, listOf(source.resLabel, source.audio).filter { it.isNotEmpty() }.joinToString(" · ")).filter { it.isNotEmpty() }.joinToString("  ·  "))
            .put("sourceKey", source.key)
            .put("provider", source.provider)
            .put("accent", "#FF8A3D")
            .put("clock", true)
            .put("plain", true)
            .put("videoId", videoId)
            .put("subtitles", subtitles)
            .put("subtitleSearch", subtitleSearch(addons, item.type, videoId, source.fileName))
        source.headers?.let { stream.put("headers", it) }
        // marquee-server's scrub pictures: its name for this file and the title it is (not for Emby copies,
        // which have Emby's own previews, nor for links that need extra headers the server can't send)
        if (MarqueeServer.connected && !source.local && source.headers == null) {
            MarqueeServer.fileKey(source.json, source.fileName)?.let { stream.put("scrubKey", it) }
            if (Regex("""^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$""").matches(videoId)) stream.put("scrubTitle", videoId)
        }
        if (resumeMs > 30_000) stream.put("startMs", resumeMs)
        // Settings → Audio & subtitles
        Prefs.audioLanguage?.let { stream.put("audioLanguage", it) }
        // "Find subtitles…" lists only this language
        stream.put("subtitleWant", Prefs.subtitleLanguage)
        when (Prefs.subtitles) {
            0 -> stream.put("subsOff", true)
            2 -> {
                stream.put("subtitleLanguage", Prefs.subtitleLanguage)
                stream.put("subsFileFirst", Prefs.subsFileFirst).put("subsSdhFirst", Prefs.subsSdhFirst)
                // the first add-on subtitle in that language starts on (the player picks again once it sees
                // the file's own tracks, by Settings: in the file first, SDH first)
                val want = Prefs.subtitleLanguage
                for (i in 0 until subtitles.length()) {
                    val sub = subtitles.optJSONObject(i) ?: continue
                    if (sameLanguage(sub.optString("lang"), want)) { sub.put("start", true); break }
                }
            }
        }
        // Settings → Playback: the next episode's countdown, or "Still watching?" after a few in a row
        this.next = if (Prefs.autoplayNext) next else null
        nextUp = next
        if (com.notdxbi.dxbi.tv.BuildConfig.DEBUG) android.util.Log.i("MarqueeWatchNext", "play $videoId from ${if (resumeMs > 30_000) resumeMs else 0}")
        this.next?.let { n ->
            stream.put("next", JSONObject().put("title", n.label).put("thumbnail", n.thumbnail))
            stream.put("upNext", "10")
            if (Prefs.stopAfter > 0 && autoInARow >= Prefs.stopAfter) stream.put("upNextAsk", true)
        }
        playing = item
        playingVideo = videoId
        playingCut = WatchState.cut(source.edition)
        savedAt = 0L; sentAt = 0L; pausedAt = 0L; wasPaused = false; left = false
        lastSource = source
        // the next episode's sources are fetched quietly while this one plays, so Next starts at once
        prefetch = this.next?.let { n -> n.videoId to scope.async { delay(20_000); sourcesFor(item, n.videoId) } }
        val json = stream.toString()
        // kept until the player closes or is left on purpose: if the app dies first (a crash, a kill, an
        // install over it), the next launch reopens this video at its spot (Bikram, 2026-11-29)
        armed = JSONObject().put("stream", json).put("item", itemJson(item)).put("videoId", videoId)
            .put("label", episodeLabel).put("cut", playingCut).toString()
        Prefs.setText(INTERRUPTED, armed)
        PlaybackBus.started(json)
        val intent = Intent(context, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_STREAM, json)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun sameLanguage(code: String, want: String): Boolean {
        val c = code.lowercase()
        if (c == want) return true
        return try { Locale.forLanguageTag(c).isO3Language == Locale.forLanguageTag(want).isO3Language } catch (_: Exception) { false }
    }

    /** What this episode is playing from, so the next one keeps the same add-on and resolution */
    private var lastSource: Source? = null
    private var prefetch: Pair<String, kotlinx.coroutines.Deferred<List<Source>>>? = null

    private suspend fun sourcesFor(item: Item, videoId: String): List<Source> {
        val addons = Session.ensureAddons().filter { it.supports("stream", item.type, videoId) && Prefs.streamsOn(it.id) }
        return addons.map { a ->
            scope.async(Dispatchers.IO) {
                withTimeoutOrNull(20_000) { try { Api.read(a.streamUrl(item.type, videoId)) { j -> j.optJSONArray("streams").objects().map { Source(a, it) } } } catch (_: Exception) { null } }.orEmpty()
            }
        }.awaitAll().flatten().filter { it.url.isNotEmpty() } +
            withTimeoutOrNull(15_000) { try { Emby.sources(item.type, videoId) } catch (_: Exception) { null } }.orEmpty()
    }

    /**
     * The countdown ran out (or Play next was pressed): the next episode, from the sources fetched while
     * this one played when they're ready. It stays with the add-on and resolution you were watching when the
     * next episode has one, else takes the best by the same ranking and limits.
     */
    private fun playNext(item: Item, n: Next, auto: Boolean) = scope.launch {
        Toast.makeText(app, "Loading ${n.label}…", Toast.LENGTH_SHORT).show()
        val ready = prefetch?.takeIf { it.first == n.videoId }?.second
        prefetch = null
        val found = (if (ready != null && ready.isCompleted) try { ready.await() } catch (_: Exception) { null } else null)
            ?.takeIf { it.isNotEmpty() } ?: run { ready?.cancel(); sourcesFor(item, n.videoId) }
        val ranked = Source.limited(found)
        val was = lastSource
        fun tier(s: Source) = when { s.res >= 2160 -> 4; s.res >= 1080 -> 2; s.res >= 720 -> 1; else -> 0 }
        val best = was?.let { w -> ranked.firstOrNull { !it.pending && it.addon.id == w.addon.id && tier(it) == tier(w) } }
            ?: ranked.firstOrNull { !it.pending } ?: ranked.firstOrNull()
        if (best == null) { Toast.makeText(app, "No sources for ${n.label}", Toast.LENGTH_LONG).show(); return@launch }
        if (auto) autoInARow++ else autoInARow = 0
        // the episode after that one, from the series' details
        val meta = Session.meta(item.type, item.id)
        val eps = meta?.optJSONArray("videos").objects().filter { it.optInt("season") > 0 }.sortedWith(compareBy({ it.optInt("season") }, { it.optInt("episode") }))
        val i = eps.indexOfFirst { it.optString("id") == n.videoId }
        val after = eps.getOrNull(i + 1)?.takeIf { i >= 0 }?.let { e ->
            val p = e.optString("id").split(':')
            Next(e.optString("id"), listOf(if (p.size >= 3) "S${p[p.size - 2]} E${p.last()}" else "", e.optString("name", e.optString("title"))).filter { it.isNotEmpty() }.joinToString(" · "), e.optString("thumbnail"))
        }
        start(app, item, n.videoId, n.label, best, Session.addons, 0, after, auto = true)
    }

    /**
     * Where the player's "Find subtitles…" asks: every subtitle add-on, also with the file's name
     * (OpenSubtitles matches releases by it), each with its add-on's name for the label.
     */
    private fun subtitleSearch(addons: List<Addon>, type: String, videoId: String, fileName: String): JSONArray {
        val out = JSONArray()
        val named = if (fileName.isEmpty()) "" else "filename=" + java.net.URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        for (a in addons.filter { it.supports("subtitles", type, videoId) }) {
            if (named.isNotEmpty()) out.put(JSONObject().put("url", a.url("subtitles", type, videoId, named)).put("name", a.name))
            out.put(JSONObject().put("url", a.url("subtitles", type, videoId)).put("name", a.name))
        }
        return out
    }

    fun language(code: String): String = try {
        Locale.forLanguageTag(code).displayLanguage.ifEmpty { code }
    } catch (_: Exception) { code }

    fun inVlc(activity: Activity, source: Source, title: String) {
        if (source.url.isEmpty()) return
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(source.url), "video/*").putExtra("title", title)
        try {
            activity.startActivity(Intent(intent).setPackage("org.videolan.vlc"))
        } catch (_: ActivityNotFoundException) {
            try { activity.startActivity(Intent.createChooser(intent, "Play with")) }
            catch (_: ActivityNotFoundException) { Toast.makeText(activity, "Install VLC to play sources there", Toast.LENGTH_LONG).show() }
        }
    }

    /** In Marquee's own player; in the YouTube app only when YouTube's addresses can't be read */
    fun trailer(activity: Activity, ytId: String, title: String = "") = scope.launch {
        val note = Toast.makeText(activity, "Loading the trailer…", Toast.LENGTH_SHORT).apply { show() }
        val s = Trailer.streams(ytId)
        note.cancel()
        if (s != null && !activity.isFinishing) {
            val stream = JSONObject()
                .put("url", s.video)
                .put("title", title.ifEmpty { "Trailer" })
                .put("subtitle", "Trailer  ·  ${s.label}")
                .put("sourceKey", "trailer/$ytId")
                .put("accent", "#FF8A3D")
                .put("clock", true)
                .put("plain", true)
                .put("trailer", true)
            s.audio?.let { stream.put("audioUrl", it) }
            playing = null // a trailer's position isn't saved to the library
            activity.startActivity(Intent(activity, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_STREAM, stream.toString()))
            return@launch
        }
        // YouTube's own player, inside Marquee
        android.util.Log.w("MarqueeTrailer", "falling back to the embedded player: ${Trailer.lastError}")
        activity.startActivity(Intent(activity, TrailerActivity::class.java).putExtra("yt", ytId))
    }

    fun youtubeApp(activity: Activity, ytId: String) {
        try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$ytId"))) }
        catch (_: ActivityNotFoundException) {
            try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$ytId"))) }
            catch (_: ActivityNotFoundException) { Toast.makeText(activity, "No app here plays YouTube trailers", Toast.LENGTH_LONG).show() }
        }
    }

    fun inWatchlist(id: String): Boolean = library[id]?.let { !it.optBoolean("removed") && !it.optBoolean("temp") } == true

    /** Adds to or takes off the Stremio library (which Trakt follows, where it's connected) */
    fun setWatchlist(item: Item, on: Boolean, done: (Boolean) -> Unit) = scope.launch {
        val entry = Api.libraryItem(library[item.id], item).put("removed", !on).put("temp", false)
        try {
            Api.libraryPut(entry)
            library[item.id] = entry
            Trakt.setWatchlist(item, on)
            done(true)
        } catch (_: Exception) { done(false) }
    }

    /** Left part-way, so it shows in Continue watching */
    fun inProgress(id: String): Boolean = library[id]?.let { !it.optBoolean("removed") && (it.optJSONObject("state")?.optLong("timeOffset") ?: 0) > 0 } == true

    /**
     * Hold OK → Mark as watched: the movie (or the episode it stopped on) counts as seen, here, on Trakt and on
     * Jellyfin, and it leaves Continue watching. [done] hears whether Stremio took the change.
     */
    fun markWatched(item: Item, done: (Boolean) -> Unit) {
        val entry = Api.libraryItem(library[item.id], item)
        val state = entry.getJSONObject("state")
        val video = state.optString("video_id").takeIf { it.isNotEmpty() && it != "null" } ?: item.id
        state.put("timeOffset", 0).put("lastWatched", Api.now()).put("timesWatched", state.optInt("timesWatched") + 1)
        if (item.type == "movie") { state.put("flaggedWatched", 1); entry.put("removed", true); Trakt.setWatchlist(item, false) }
        // its own spot and bar go too (WatchState also keeps it in the watched set)
        WatchState.markedWatched(video)
        save(entry, done)
        Trakt.watched(item, video)
        scope.launch { Emby.markPlayed(item.type, video) }
    }

    /** The Watched chip pressed again: the film is unwatched again, here and on Trakt (it does not go back on My List) */
    fun markUnwatched(item: Item, done: (Boolean) -> Unit) {
        val entry = Api.libraryItem(library[item.id], item)
        entry.getJSONObject("state").put("timesWatched", 0).put("flaggedWatched", 0).put("timeOffset", 0)
        WatchState.unmarkedWatched(item.id)
        save(entry, done)
        Trakt.watched(item, item.id, on = false)
    }

    /** Hold OK → Remove from Continue: forgets where it stopped, nothing else (not marked as seen) */
    fun dropProgress(item: Item, done: (Boolean) -> Unit) {
        val entry = library[item.id]?.let { Api.libraryItem(it, item) } ?: return done(false)
        entry.getJSONObject("state").put("timeOffset", 0)
        save(entry, done)
    }

    private fun save(entry: JSONObject, done: (Boolean) -> Unit) {
        val id = entry.optString("_id")
        val before = library[id]
        library[id] = entry
        scope.launch {
            try { Api.libraryPut(entry); done(true) }
            catch (_: Exception) { before?.let { library[id] = it }; done(false) }
        }
    }

    // ---- What the player reports ----
    // Progress is kept while it plays, not only when the player closes: the TV turned off or the Home
    // button left no close, so the spot was lost (Bikram, 2026-11-29: "episode progress isn't tracked")
    private var savedAt = 0L
    private var sentAt = 0L
    private var pausedAt = 0L
    private var wasPaused = false

    override fun onProgress(positionMs: Long, durationMs: Long, paused: Boolean) {
        val item = playing ?: return
        // back in the player after Home: an interruption from here on reopens it again
        if (left && !paused && armed.isNotEmpty()) { left = false; Prefs.setText(INTERRUPTED, armed) }
        val pausedNow = paused && !wasPaused
        wasPaused = paused
        if (durationMs <= 0 || positionMs < 60_000 || positionMs > durationMs * 0.9) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!pausedNow && now - savedAt < 5_000) return
        savedAt = now
        // kept on this TV at every report; the Marquee server hears every 10 s while it plays and at once on a
        // pause (Home and TV off pause the player too) and tells Trakt. Buffering reads as paused too, so a
        // pause is sent at most every 30 s.
        val pauseSent = pausedNow && now - pausedAt > 30_000
        if (pauseSent) pausedAt = now
        val report = when { pauseSent -> "paused"; !paused && now - sentAt >= 10_000 -> "playing"; else -> null }
        if (report != null) sentAt = now
        WatchState.stopped(item, playingVideo, positionMs, durationMs, done = false, report = report, cut = playingCut)
        val entry = Api.libraryItem(library[item.id], item).put("removed", false)
        entry.getJSONObject("state").put("lastWatched", Api.now()).put("timeOffset", positionMs)
            .put("duration", durationMs).put("video_id", playingVideo)
        library[item.id] = entry
        if (pauseSent) scope.launch { try { Api.libraryPut(entry) } catch (_: Exception) { } }
    }
    override fun onPartyTick(positionMs: Long, durationMs: Long, paused: Boolean, buffering: Boolean, rate: Float) = Unit
    override fun onPartyLeave() = Unit

    /** What the next launch reopens if the app dies while this video plays; set again when it plays on after Home */
    private var armed = ""
    private var left = false
    override fun onLeft() { left = true; Prefs.setText(INTERRUPTED, "") }

    private const val INTERRUPTED = "interrupted_play"

    private fun itemJson(i: Item) = JSONObject().put("id", i.id).put("type", i.type).put("name", i.name).put("poster", i.poster)
        .put("background", i.background).put("description", i.description).put("year", i.year)

    /**
     * On launch: the video that was playing when the app died (a crash, a kill, an install over it) opens again,
     * on the same source, at the spot kept for it. Nothing after a normal close or after Home / TV off.
     */
    fun resumeInterrupted(context: android.content.Context): Boolean {
        val saved = Prefs.text(INTERRUPTED).takeIf { it.isNotEmpty() } ?: return false
        Prefs.setText(INTERRUPTED, "")
        val j = try { JSONObject(saved) } catch (_: Exception) { return false }
        val stream = try { JSONObject(j.optString("stream")) } catch (_: Exception) { return false }
        val o = j.optJSONObject("item") ?: return false
        val item = Item(o.optString("id"), o.optString("type"), o.optString("name"), o.optString("poster"),
            o.optString("background"), o.optString("description"), o.optString("year"))
        val videoId = j.optString("videoId")
        val cut = j.optString("cut")
        val at = WatchState.spotFor(videoId, cut)?.ms ?: stream.optLong("startMs")
        if (at > 30_000) stream.put("startMs", at) else stream.remove("startMs")
        // no Up Next: this episode's next one was looked up by the page that started it
        stream.remove("next"); stream.remove("upNext"); stream.remove("upNextAsk")
        playing = item
        playingVideo = videoId
        playingCut = cut
        next = null; nextUp = null; lastSource = null; prefetch = null
        savedAt = 0L; sentAt = 0L; pausedAt = 0L; wasPaused = false
        val json = stream.toString()
        armed = saved; left = false
        Prefs.setText(INTERRUPTED, saved)
        PlaybackBus.started(json)
        val intent = Intent(context, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_STREAM, json)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }

    override fun onClosed() {
        armed = ""; left = false
        Prefs.setText(INTERRUPTED, "")
        val close = PlaybackBus.takePendingClose()?.let { JSONObject(it) } ?: return
        val item = playing ?: return
        val n = next
        if (close.optBoolean("next") && n != null) playNext(item, n, close.optBoolean("auto"))
        else autoInARow = 0
        val time = close.optLong("timeMs")
        val duration = close.optLong("durationMs")
        if (duration <= 0 || time < 60_000 && !close.optBoolean("ended")) return
        val done = close.optBoolean("ended") || time > duration * 0.9
        val entry = Api.libraryItem(library[item.id], item).put("removed", false)
        val state = entry.getJSONObject("state")
        state.put("lastWatched", Api.now())
            .put("timeOffset", if (done) 0 else time)
            .put("duration", duration)
            .put("video_id", playingVideo)
            .put("timeWatched", state.optLong("timeWatched") + time)
            .put("overallTimeWatched", state.optLong("overallTimeWatched") + time)
        if (done) state.put("timesWatched", state.optInt("timesWatched") + 1).put("flaggedWatched", if (item.type == "movie") 1 else state.optInt("flaggedWatched"))
        // a finished film (ended, or past 90%) leaves My List: the list is for what is still unwatched
        if (done && item.type == "movie") { entry.put("removed", true); Trakt.setWatchlist(item, false) }
        library[item.id] = entry
        scope.launch { try { Api.libraryPut(entry) } catch (_: Exception) { } }
        if (done) Trakt.watched(item, playingVideo)
        // one spot per film or episode, here and on Trakt (the library keeps only the last episode)
        WatchState.stopped(item, playingVideo, time, duration, done, cut = playingCut)
        // an episode finished: the home screen's card moves on to the next one
        if (done && item.type == "series") nextUp?.let { WatchNext.upNext(item, it) }
    }
}
