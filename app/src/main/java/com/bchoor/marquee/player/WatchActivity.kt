package com.bchoor.marquee.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.notdxbi.dxbi.tv.AudioMemory
import com.notdxbi.dxbi.tv.Bitrates
import com.notdxbi.dxbi.tv.KeepTextFactory
import com.notdxbi.dxbi.tv.SubOverlay
import com.notdxbi.dxbi.tv.TvAudioSink
import com.notdxbi.dxbi.tv.marquee.Api
import com.notdxbi.dxbi.tv.marquee.MarqueeServer
import com.notdxbi.dxbi.tv.marquee.Play
import com.notdxbi.dxbi.tv.marquee.Prefs
import com.notdxbi.dxbi.tv.marquee.ScrubThumbs
import com.notdxbi.dxbi.tv.marquee.ServerScrub
import com.notdxbi.dxbi.tv.marquee.Ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Clean-room Marquee-native video player [AppCompatActivity] built directly on AndroidX Media3
 * (Apache-2.0) and Marquee's own playback modules ([TvAudioSink], [KeepTextFactory], [SubOverlay],
 * [Bitrates], [AudioMemory], [ScrubThumbs], [PlayerOverlay]).
 */
@OptIn(UnstableApi::class)
class WatchActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_STREAM = "stream"
        private const val PROGRESS_TICK_MS = 5_000L
        private const val DEFAULT_DEAD_TIMEOUT_MS = 20_000L

        private val RESOLVED_CACHE = ConcurrentHashMap<String, String>()
        private val RD_FAILED_CLIP = Regex("""/videos/[^/]+_v\d+\.mp4$""", RegexOption.IGNORE_CASE)
        private val DASH_UUID_NO_DASH = Regex(
            """(urn:uuid:|default_KID=")([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})("?)""",
        )
    }

    private lateinit var playerView: PlayerView
    private lateinit var exo: ExoPlayer
    private lateinit var frameCrop: FrameCrop
    private lateinit var overlay: PlayerOverlay
    private lateinit var subOverlay: SubOverlay
    private val audioEnhance = AudioEnhance()

    private val handler = Handler(Looper.getMainLooper())
    private var serverScrub: ServerScrub? = null
    private var streamJson = JSONObject()
    private var playUrl = ""
    private var sourceKey = ""
    private var titleMs = 0L
    private var lastTry = false
    private var hasFirstFrame = false
    private var closed = false
    private var closeReason = "back"
    private var audioRestored = false
    private var dataSourceFactory: DataSource.Factory? = null

    private val progressTick = object : Runnable {
        override fun run() {
            if (::exo.isInitialized && !closed) {
                val dur = exo.duration.coerceAtLeast(0L)
                if (dur > 0L) PlayerEvents.emitProgress(exo.currentPosition.coerceAtLeast(0L), dur, !exo.isPlaying)
                handler.postDelayed(this, PROGRESS_TICK_MS)
            }
        }
    }

    private val deadWatchdog = Runnable {
        if (!hasFirstFrame && !closed) handleDeadSource("Timed out waiting for picture")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val raw = intent.getStringExtra(EXTRA_STREAM).orEmpty()
        streamJson = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        playUrl = streamJson.optString("url")
        if (playUrl.isEmpty()) {
            finish()
            return
        }
        sourceKey = streamJson.optString("sourceKey")
        titleMs = streamJson.optLong("titleMs", 0L)
        lastTry = streamJson.optBoolean("lastTry", false)
        audioEnhance.preset = if (Prefs.nightMode) AudioEnhance.Preset.NIGHT else AudioEnhance.Preset.OFF

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply {
            useController = false
            setBackgroundColor(Color.BLACK)
            setShutterBackgroundColor(Color.BLACK)
        }
        root.addView(playerView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        enterFullscreen()
        styleSubtitles(playerView.subtitleView)

        Bitrates.reset()
        val dsFactory = buildDataSourceFactory(streamJson)
        dataSourceFactory = dsFactory

        val renderers = MarqueeRenderersFactory(this)
        val extractors = Bitrates.factory(DefaultExtractorsFactory())
        val mediaSourceFactory = KeepTextFactory(
            DefaultMediaSourceFactory(dsFactory, extractors)
                .setLoadErrorHandlingPolicy(Retry429Policy()),
        )

        exo = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(buildLoadControl())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        playerView.player = exo
        frameCrop = FrameCrop(playerView)
        subOverlay = SubOverlay(exo, playerView.subtitleView!!) { overlay.currentSubtitleDelayMs }

        val localCopy = ScrubThumbs.isLibrary(playUrl) || streamJson.optBoolean("localCopy", false)
        val nextObj = streamJson.optJSONObject("next")
        val spec = PlayerOverlay.StreamSpec(
            title = streamJson.optString("title", "Marquee"),
            episode = streamJson.optString("episode"),
            badgeLine = streamJson.optString("badgeLine").ifEmpty { streamJson.optString("subtitle") },
            provider = streamJson.optString("provider"),
            sourceKey = sourceKey,
            localCopy = localCopy,
            hasNext = nextObj != null,
            nextTitle = nextObj?.optString("title").orEmpty(),
            showClock = streamJson.optBoolean("clock", true),
        )
        overlay = PlayerOverlay(this, root, exo, frameCrop, audioEnhance, subOverlay, spec)

        applyInitialTrackPreferences(streamJson)
        exo.addListener(playerListener)

        val mediaItem = buildMediaItem(streamJson)
        val startMs = streamJson.optLong("startMs", 0L).coerceAtLeast(0L)
        if (startMs > 0L) exo.setMediaItem(mediaItem, startMs) else exo.setMediaItem(mediaItem)
        exo.playWhenReady = true
        exo.prepare()

        loadScrubPreviews(streamJson)
        val deadAfter = streamJson.optLong("deadAfterMs", DEFAULT_DEAD_TIMEOUT_MS).coerceAtLeast(3_000L)
        handler.postDelayed(deadWatchdog, deadAfter)
        handler.postDelayed(progressTick, PROGRESS_TICK_MS)
    }

    private fun buildLoadControl(): DefaultLoadControl {
        val aheadMs = Prefs.loadAheadS * 1000
        val startMs = Prefs.startAfterS * 1000
        val maxHeapMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt()
        val capMb = Prefs.memoryCapMb.coerceAtMost((maxHeapMb - 128).coerceAtLeast(64))
        return DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
            .setBufferDurationsMs(aheadMs, aheadMs.coerceAtLeast(30_000), startMs, (startMs * 2).coerceAtMost(10_000))
            .setTargetBufferBytes(capMb * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    private fun buildDataSourceFactory(stream: JSONObject): DataSource.Factory {
        val headers = mutableMapOf<String, String>()
        stream.optJSONObject("headers")?.let { h ->
            h.keys().forEach { k -> headers[k] = h.optString(k) }
        }
        val httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val base = OkHttpDataSource.Factory(httpClient).apply {
            if (headers.isNotEmpty()) setDefaultRequestProperties(headers)
        }
        val manifestType = stream.optString("manifestType")
        val mainUri = if (manifestType.isNotEmpty()) Uri.EMPTY else Uri.parse(playUrl)
        val dashUri = if (manifestType == "dash") Uri.parse(playUrl) else Uri.EMPTY

        return DataSource.Factory {
            val resolved = ResolvingSource(base.createDataSource(), httpClient)
            val checked = DeadClipSource(resolved, mainUri) { !hasFirstFrame }
            DashUuidFixSource(checked, dashUri)
        }
    }

    private fun buildMediaItem(stream: JSONObject): MediaItem {
        val builder = MediaItem.Builder().setUri(Uri.parse(playUrl))
        when (stream.optString("manifestType")) {
            "dash" -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
            "hls" -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        stream.optJSONObject("drm")?.let { d ->
            if (d.optString("type") == "widevine") {
                val lic = d.optString("licenseUrl")
                if (lic.isNotEmpty()) {
                    val licHeaders = mutableMapOf<String, String>()
                    d.optJSONObject("licenseHeaders")?.let { h ->
                        h.keys().forEach { k -> licHeaders[k] = h.optString(k) }
                    }
                    builder.setDrmConfiguration(
                        MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                            .setLicenseUri(lic)
                            .setLicenseRequestHeaders(licHeaders)
                            .build(),
                    )
                }
            }
        }
        val subs = mutableListOf<MediaItem.SubtitleConfiguration>()
        val arr = stream.optJSONArray("subtitles") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val u = s.optString("url")
            if (u.isEmpty()) continue
            val mime = guessSubtitleMime(u)
            subs += MediaItem.SubtitleConfiguration.Builder(Uri.parse(u))
                .setMimeType(mime)
                .setLanguage(s.optString("lang").ifEmpty { null })
                .setLabel(s.optString("label").ifEmpty { null })
                .setSelectionFlags(if (s.optBoolean("start")) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
        if (subs.isNotEmpty()) builder.setSubtitleConfigurations(subs)
        return builder.build()
    }

    private fun applyInitialTrackPreferences(stream: JSONObject) {
        val params = exo.trackSelectionParameters.buildUpon()
        stream.optString("audioLanguage").takeIf { it.isNotEmpty() }?.let { params.setPreferredAudioLanguage(it) }
        if (stream.optBoolean("subsOff")) {
            params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            stream.optString("subtitleLanguage").takeIf { it.isNotEmpty() }?.let { params.setPreferredTextLanguage(it) }
        }
        exo.trackSelectionParameters = params.build()
    }

    private fun loadScrubPreviews(stream: JSONObject) {
        // 1. Optional direct BIF URL (used for emulator demos & local tests)
        val directBif = stream.optString("bifUrl")
        if (directBif.isNotEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                val bytes = runCatching {
                    Api.http.newCall(Request.Builder().url(directBif).build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.bytes() else null
                    }
                }.getOrNull()
                val parsed = bytes?.let { ScrubThumbs.parse(it) }
                if (parsed != null) withContext(Dispatchers.Main) { overlay.setThumbs(parsed) }
            }
            return
        }
        // 2. Jellyfin Trickplay tiles for local copies
        if (ScrubThumbs.isLibrary(playUrl)) {
            lifecycleScope.launch {
                val parsed = ScrubThumbs.load(playUrl)
                if (parsed != null) overlay.setThumbs(parsed)
            }
            return
        }
        // 3. marquee-server live BIF generation for remote streams
        val key = stream.optString("scrubKey")
        if (key.isNotEmpty() && MarqueeServer.connected) {
            serverScrub = ServerScrub(
                key = key,
                streamUrl = playUrl,
                title = stream.optString("scrubTitle"),
                lengthMs = { if (::exo.isInitialized) exo.duration.coerceAtLeast(0L) else 0L },
                onPictures = { parsed -> runOnUiThread { overlay.setThumbs(parsed) } },
            ).also { it.start(lifecycleScope) }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (!hasFirstFrame) {
                hasFirstFrame = true
                handler.removeCallbacks(deadWatchdog)
                overlay.onFirstFrame()
                PlayerEvents.emitFirstFrame()
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                frameCrop.onVideoPlaying()
                if (Prefs.matchFrameRate) matchDisplayRefreshRate(exo.videoFormat?.frameRate ?: 0f)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (!audioRestored) {
                audioRestored = true
                if (AudioMemory.has(this@WatchActivity, sourceKey)) {
                    AudioMemory.restore(this@WatchActivity, sourceKey, exo, tracks)
                } else {
                    AudioMemory.preferDolby(exo, tracks)
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    overlay.onStall()
                    if (!hasFirstFrame) overlay.setLoading("Buffering…")
                }
                Player.STATE_READY -> {
                    overlay.setLoading(null)
                    if (titleMs > 600_000L && exo.duration in 1L..59_999L) {
                        handleDeadSource("Source returned a short error clip")
                        return
                    }
                    frameCrop.onVideoPlaying()
                }
                Player.STATE_ENDED -> closePlayer("ended")
            }
            overlay.onPlaybackStateChanged()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            overlay.onPlaybackStateChanged()
            if (!isPlaying && exo.duration > 0L) {
                PlayerEvents.emitProgress(exo.currentPosition.coerceAtLeast(0L), exo.duration, paused = true)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val isDead = error.cause is DeadClipException || !hasFirstFrame
            if (isDead) {
                handleDeadSource(error.message ?: "Source failed to play")
            } else {
                Toast.makeText(this@WatchActivity, "Playback error: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
                closePlayer("error")
            }
        }
    }

    private fun handleDeadSource(reason: String) {
        handler.removeCallbacks(deadWatchdog)
        if (lastTry) {
            PlayerEvents.emitDeadFinal()
            openSourcesOverlay()
        } else {
            overlay.setLoading(reason)
            closePlayer("dead")
        }
    }

    fun playNextEpisode() = closePlayer("next")

    fun openSourcesOverlay() {
        val intent = Play.sourcesIntent(this)
        if (intent != null) {
            startActivity(intent)
        } else {
            overlay.flash("No other sources")
        }
    }

    fun openExternalPlayer() {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(playUrl), "video/*")
            putExtra("title", streamJson.optString("title"))
        }
        runCatching { startActivity(viewIntent) }
            .onFailure { overlay.flash("No external player installed") }
    }

    fun searchAddonSubtitles() {
        val searchArr = streamJson.optJSONArray("subtitleSearch")
        if (searchArr == null || searchArr.length() == 0) {
            overlay.flash("No subtitle add-ons configured")
            return
        }
        val ds = dataSourceFactory ?: return
        val want = streamJson.optString("subtitleWant", Prefs.subtitleLanguage)
        overlay.flash("Searching subtitles…")
        lifecycleScope.launch(Dispatchers.IO) {
            var foundUrl: String? = null
            for (i in 0 until searchArr.length()) {
                val url = searchArr.optString(i)
                if (url.isEmpty()) continue
                val body = runCatching {
                    Api.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string() else null
                    }
                }.getOrNull() ?: continue
                val subs = runCatching { JSONObject(body).optJSONArray("subtitles") }.getOrNull() ?: continue
                for (j in 0 until subs.length()) {
                    val s = subs.optJSONObject(j) ?: continue
                    if (Play.sameLanguage(s.optString("lang"), want)) {
                        foundUrl = s.optString("url").ifEmpty { null }
                        if (foundUrl != null) break
                    }
                }
                if (foundUrl != null) break
            }
            val picked = foundUrl
            if (picked == null) {
                withContext(Dispatchers.Main) { overlay.flash("No matching subtitles found") }
                return@launch
            }
            val parsed = SubOverlay.load(ds, picked, guessSubtitleMime(picked))
            withContext(Dispatchers.Main) {
                if (parsed != null) {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                    subOverlay.show(picked, parsed)
                    overlay.flash("Loaded subtitles")
                } else {
                    overlay.flash("Couldn't read subtitle file")
                }
            }
        }
    }

    private fun styleSubtitles(view: SubtitleView?) {
        view ?: return
        val bg = if (Prefs.subtitleBox) Ui.PANEL else Color.TRANSPARENT
        view.setStyle(
            CaptionStyleCompat(
                Color.WHITE,
                bg,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                Color.BLACK,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
            ),
        )
        view.setFractionalTextSize(Prefs.subtitleSize)
        view.setBottomPaddingFraction(0.055f)
    }

    private fun matchDisplayRefreshRate(fps: Float) {
        if (fps <= 0f || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        val cur = disp?.mode ?: return
        val match = disp.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .minByOrNull { m ->
                minOf(abs(m.refreshRate - fps), abs(m.refreshRate - fps * 2f))
            } ?: return
        val diff = minOf(abs(match.refreshRate - fps), abs(match.refreshRate - fps * 2f))
        if (diff < 0.2f && match.modeId != cur.modeId) {
            window.attributes = window.attributes.apply { preferredDisplayModeId = match.modeId }
        }
    }

    private fun enterFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctl ->
                ctl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                ctl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::overlay.isInitialized && overlay.handleKeyEvent(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN && (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE)) {
            closePlayer("back")
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun closePlayer(reason: String) {
        if (closed) return
        closed = true
        closeReason = reason
        val pos = if (::exo.isInitialized) exo.currentPosition.coerceAtLeast(0L) else 0L
        val dur = if (::exo.isInitialized) exo.duration.coerceAtLeast(0L) else 0L
        PlayerEvents.emitClosed(reason, pos, dur)
        finish()
    }

    override fun onStop() {
        super.onStop()
        if (::exo.isInitialized) {
            val dur = exo.duration.coerceAtLeast(0L)
            if (dur > 0L) PlayerEvents.emitProgress(exo.currentPosition.coerceAtLeast(0L), dur, paused = true)
            exo.pause()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        serverScrub?.pause()
        if (::overlay.isInitialized) overlay.release()
        if (::frameCrop.isInitialized) frameCrop.release()
        if (::subOverlay.isInitialized) subOverlay.release()
        if (::exo.isInitialized) {
            exo.removeListener(playerListener)
            exo.release()
        }
        super.onDestroy()
    }

    // ---- Media3 renderers & network helpers ----

    private inner class MarqueeRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
        init {
            setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
            setEnableDecoderFallback(true)
            setMediaCodecSelector { mime, secure, tunneling ->
                when (mime) {
                    MimeTypes.AUDIO_DTS,
                    MimeTypes.AUDIO_DTS_HD,
                    MimeTypes.AUDIO_DTS_EXPRESS,
                    MimeTypes.AUDIO_DTS_X,
                    MimeTypes.AUDIO_TRUEHD -> emptyList()
                    else -> MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                }
            }
        }

        override fun buildTextRenderers(
            context: Context,
            output: TextOutput,
            outputLooper: Looper,
            extensionRendererMode: Int,
            out: ArrayList<Renderer>,
        ) {
            val built = ArrayList<Renderer>()
            super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, built)
            built.mapTo(out) { SubtitleOffset(it) { overlay.currentSubtitleDelayMs * 1000L } }
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink = TvAudioSink(
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(audioEnhance))
                .build(),
        )
    }

    private class Retry429Policy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val cause = loadErrorInfo.exception
            if (cause is DeadClipException) return C.TIME_UNSET
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                if (cause.responseCode == 429) {
                    val attempt = loadErrorInfo.errorCount
                    return if (attempt <= 4) 2_000L shl (attempt - 1) else C.TIME_UNSET
                }
                if (cause.responseCode in 400..499) return C.TIME_UNSET
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    private class DeadClipException(message: String) : IOException(message)

    /** Resolves `/resolve/` redirect links once and caches the final CDN URL to prevent 429 storms. */
    private class ResolvingSource(
        private val up: DataSource,
        private val http: OkHttpClient,
    ) : DataSource by up {
        override fun open(dataSpec: DataSpec): Long {
            val raw = dataSpec.uri.toString()
            if (!raw.contains("/resolve/")) return up.open(dataSpec)
            val cached = RESOLVED_CACHE[raw] ?: run {
                val req = Request.Builder().url(raw).header("Range", "bytes=0-0").build()
                runCatching {
                    http.newCall(req).execute().use { r ->
                        if (r.isSuccessful) r.request.url.toString().also { RESOLVED_CACHE[raw] = it } else null
                    }
                }.getOrNull()
            }
            return if (cached != null) {
                up.open(dataSpec.buildUpon().setUri(Uri.parse(cached)).build())
            } else {
                up.open(dataSpec)
            }
        }
    }

    /** Detects Real-Debrid failed-file video redirects and tiny error clips on progressive files. */
    private class DeadClipSource(
        private val up: DataSource,
        private val mainUri: Uri,
        private val isEarly: () -> Boolean,
    ) : DataSource by up {
        override fun open(dataSpec: DataSpec): Long {
            val len = up.open(dataSpec)
            if (mainUri != Uri.EMPTY && dataSpec.uri == mainUri && isEarly()) {
                val finalUrl = up.uri?.toString().orEmpty()
                if (RD_FAILED_CLIP.containsMatchIn(finalUrl)) {
                    up.close()
                    throw DeadClipException("Source redirected to failed-file clip")
                }
                if (len in 1L until 1_048_576L && dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()) {
                    up.close()
                    throw DeadClipException("Source returned tiny non-video payload")
                }
            }
            return len
        }
    }

    /** Repairs dashless UUIDs in DASH ContentProtection tags (PR #147 Hulu/plugin compatibility). */
    private class DashUuidFixSource(
        private val up: DataSource,
        private val manifestUri: Uri,
    ) : DataSource by up {
        private var rewritten: ByteArray? = null
        private var cursor = 0
        private var resolvedUri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            if (manifestUri == Uri.EMPTY || dataSpec.uri != manifestUri) {
                rewritten = null
                return up.open(dataSpec)
            }
            up.open(dataSpec)
            resolvedUri = up.uri
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            try {
                while (true) {
                    val n = up.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    out.write(buf, 0, n)
                }
            } finally {
                up.close()
            }
            val fixed = out.toString("UTF-8").replace(DASH_UUID_NO_DASH) { m ->
                m.groupValues[1] + m.groupValues.subList(2, 7).joinToString("-") + m.groupValues[7]
            }
            rewritten = fixed.toByteArray(Charsets.UTF_8)
            cursor = 0
            return rewritten!!.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val bytes = rewritten ?: return up.read(buffer, offset, length)
            if (cursor >= bytes.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, bytes.size - cursor)
            System.arraycopy(bytes, cursor, buffer, offset, n)
            cursor += n
            return n
        }

        override fun getUri(): Uri? = if (rewritten != null) resolvedUri else up.uri
        override fun close() {
            if (rewritten != null) rewritten = null else up.close()
        }
    }

    private fun guessSubtitleMime(url: String): String = when {
        url.contains(".vtt", true) -> MimeTypes.TEXT_VTT
        url.contains(".ass", true) || url.contains(".ssa", true) -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}
