package com.notdxbi.dxbi.tv

import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import timber.log.Timber
import com.notdxbi.dxbi.tv.marquee.LogFile

/**
 * The native player: plays the stream Stremio picked (MKV, HEVC, HDR and surround sound included,
 * as far as the TV's hardware can), with the addons' subtitles. Reports its position back so the
 * watch progress is kept.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {
    private var playUrl = ""
    private val subConfigs = mutableListOf<MediaItem.SubtitleConfiguration>()
    private var drm: MediaItem.DrmConfiguration? = null
    private var mime: String? = null

    /** "drm": {"type": "widevine", "licenseUrl", "licenseHeaders": {}} from a plugin stream, or null */
    private fun drmOf(stream: JSONObject): MediaItem.DrmConfiguration? {
        val d = stream.optJSONObject("drm") ?: return null
        if (d.optString("type") != "widevine") return null
        val license = d.optString("licenseUrl").ifEmpty { return null }
        val headers = mutableMapOf<String, String>()
        d.optJSONObject("licenseHeaders")?.let { h -> h.keys().forEach { k -> headers[k] = h.optString(k) } }
        return MediaItem.DrmConfiguration.Builder(androidx.media3.common.C.WIDEVINE_UUID)
            .setLicenseUri(license)
            .setLicenseRequestHeaders(headers)
            // a DRM session (so a secure decoder) from the first frame: Hulu opens with a clear 5 s bumper period
            // before the encrypted episode, and switching the decoder to secure at that boundary stalls on the Cube
            .setForceSessionsForAudioAndVideoTracks(true)
            .build()
    }
    private val subSeen = mutableSetOf<String>()
    private var subSearch: org.json.JSONArray? = null
    private var separateAudio = false
    /** A trailer's sound tracks' names, in the order they were merged after the picture (source 1 = the original) */
    private var audioLabels: List<String> = emptyList()
    /** The name of one of a trailer's sound tracks (merged tracks' ids start "<source>:"), else null */
    fun trackLabel(f: androidx.media3.common.Format): String? =
        if (audioLabels.isEmpty()) null else f.id?.substringBefore(':')?.toIntOrNull()?.let { audioLabels.getOrNull(it - 1) }

    /** Whether the subtitles menu can offer "Find more subtitles" (the page sent where to ask) */
    fun canFindSubtitles() = !separateAudio && (subSearch?.length() ?: 0) > 0

    /** One subtitle an add-on offers: [matched] when it was found by this file's name; [loaded] when the video has it */
    class FoundSub(val url: String, val lang: String, val addon: String, val matched: Boolean, val loaded: Boolean)

    /** The subtitle id each loaded address has, to pick it once the video reloads */
    private val subIds = mutableMapOf<String, String>()
    private var pendingSub: String? = null

    /**
     * Every subtitle the add-ons offer for this video (asked again, also by the file's name, with a longer
     * wait than at the start), the ones found by the file's name first. [done] gets the list.
     */
    fun searchSubtitles(done: (List<FoundSub>) -> Unit) {
        val search = subSearch ?: return done(emptyList())
        lifecycleScope.launch {
            val found = kotlinx.coroutines.coroutineScope {
                (0 until search.length()).mapNotNull { search.optJSONObject(it) }.map { q ->
                    async {
                        val byName = "filename=" in q.optString("url")
                        try { com.notdxbi.dxbi.tv.marquee.Api.read(q.optString("url"), 20_000) { j -> j.optJSONArray("subtitles")
                            ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Triple(q.optString("name"), byName, it) } } ?: emptyList() } }
                        catch (_: Exception) { emptyList() }
                    }
                }.awaitAll().flatten()
            }
            val byUrl = LinkedHashMap<String, FoundSub>()
            // only the preferred language (Settings → Subtitle language)
            val want = currentStream?.optString("subtitleWant").orEmpty()
            for ((name, byName, sub) in found) {
                val u = sub.optString("url").takeIf { it.isNotEmpty() } ?: continue
                if (want.isNotEmpty() && !com.notdxbi.dxbi.tv.marquee.Play.sameLanguage(sub.optString("lang"), want)) continue
                val had = byUrl[u]
                if (had == null || byName && !had.matched) byUrl[u] = FoundSub(u, sub.optString("lang"), name, byName, u in subSeen)
            }
            // the subtitles loaded at the start count too, though an add-on may not offer them again
            done(byUrl.values.sortedByDescending { it.matched })
        }
    }

    fun subtitleIdOf(url: String): String? = subIds[url]

    /** Subtitles found after the start, shown by us over the picture (no reload), newest last */
    val addedSubs = mutableListOf<FoundSub>()
    private val parsedSubs = mutableMapOf<String, SubOverlay.Parsed>()
    private var overlay: SubOverlay? = null
    private var subSource: androidx.media3.datasource.DataSource.Factory? = null

    /** The address of the found subtitle on screen, or null */
    fun ownSubtitle(): String? = overlay?.url

    /** The player's own subtitles were picked (a track or Off): ours go away */
    fun ownSubtitleOff() = overlay?.hide()

    /**
     * Switches to [sub] without stopping the picture: a track the video has is just turned on; one
     * found later is downloaded and shown over the picture by us ([SubOverlay]). Only when it can't be
     * read that way is it added to the video, which reloads where it is.
     */
    fun useSubtitle(sub: FoundSub) {
        val exo = player ?: return
        val known = subIds[sub.url]
        if (known != null && selectSubtitle(known, exo.currentTracks)) { overlay?.hide(); return }
        parsedSubs[sub.url]?.let { showOwn(sub, it); return }
        val source = subSource
        if (known == null && source != null && overlay != null) {
            lifecycleScope.launch {
                val parsed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SubOverlay.load(source, sub.url, subtitleMime(sub.url)) }
                if (player !== exo) return@launch
                if (parsed != null) { parsedSubs[sub.url] = parsed; showOwn(sub, parsed) } else reloadWith(sub)
            }
            return
        }
        reloadWith(sub)
    }

    private fun showOwn(sub: FoundSub, parsed: SubOverlay.Parsed) {
        val exo = player ?: return
        subSeen += sub.url
        if (addedSubs.none { it.url == sub.url }) addedSubs += sub
        // the player's own subtitles off: with every track kept loaded (KeepText) this changes nothing else
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        overlay?.show(sub.url, parsed)
    }

    /** The old way: adds [sub] to the video, which loads again where it is */
    private fun reloadWith(sub: FoundSub) {
        val exo = player ?: return
        overlay?.hide()
        val known = subIds[sub.url]
        if (known == null) {
            val id = "found-${subConfigs.size}"
            subIds[sub.url] = id
            subSeen += sub.url
            subConfigs += MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                .setId(id)
                .setMimeType(subtitleMime(sub.url))
                .setLanguage(sub.lang.ifEmpty { null })
                .setLabel("${com.notdxbi.dxbi.tv.marquee.Play.language(sub.lang)} · ${sub.addon}")
                .build()
            val at = exo.currentPosition
            exo.setMediaItem(MediaItem.Builder().setUri(Uri.parse(playUrl)).setMimeType(mime).setDrmConfiguration(drm).setSubtitleConfigurations(subConfigs.toList()).build(), at)
            exo.prepare()
        }
        pendingSub = subIds[sub.url]
    }

    /**
     * Settings → Subtitles "Always": of the tracks in the chosen language, the one to start with. A track
     * inside the video beats an add-on's (Settings: In the file first), SDH beats plain (SDH first), and a
     * forced-only track comes last. Changed only when it differs from what the player chose by itself.
     */
    private fun pickStartSubtitle(tracks: Tracks) {
        val exo = player ?: return
        val want = currentStream?.optString("subtitleLanguage").orEmpty().ifEmpty { return }
        val fileFirst = currentStream?.optBoolean("subsFileFirst", true) ?: true
        val sdhFirst = currentStream?.optBoolean("subsSdhFirst", true) ?: true
        val added = subIds.values.toSet()
        fun lang3(l: String?) = try { java.util.Locale.forLanguageTag(l ?: "").isO3Language } catch (_: Exception) { l.orEmpty() }
        data class T(val g: Tracks.Group, val i: Int, val score: Int)
        val all = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { i ->
            val f = g.getTrackFormat(i)
            val inFile = added.none { id -> f.id == id || f.id?.endsWith(":$id") == true }
            val words = "${f.label.orEmpty()} ${f.id.orEmpty()}".lowercase()
            val sdh = f.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0 || Regex("\\b(sdh|cc|hearing|hi)\\b").containsMatchIn(words)
            val forced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0 || "forced" in words
            T(g, i, (if (inFile == fileFirst) 4 else 0) + (if (sdh == sdhFirst) 2 else 0) + (if (forced) 0 else 8))
        } }.filter { lang3(it.g.getTrackFormat(it.i).language) == lang3(want) }
        val best = all.maxByOrNull { it.score } ?: return
        if (best.g.isTrackSelected(best.i)) return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(best.g.mediaTrackGroup, best.i))
            .build()
    }

    /** Turns on the subtitle track with this id; false when the video doesn't have it (yet) */
    private fun selectSubtitle(id: String, tracks: Tracks): Boolean {
        val exo = player ?: return false
        for (g in tracks.groups) if (g.type == C.TRACK_TYPE_TEXT) for (i in 0 until g.length) {
            val fid = g.getTrackFormat(i).id ?: continue
            if (fid == id || fid.endsWith(":$id")) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i))
                    .build()
                return true
            }
        }
        return false
    }

    private lateinit var playerView: PlayerView
    private lateinit var controls: Controls
    private var extras: PlayerHooks? = null
    // the subtitles' size (Stremio's setting), put back after the phone app's small window's bigger one
    // a little under Media3's 5.33% of the screen's height, the size TV players use
    private var subtitleSize = 0.045f
    private lateinit var zoom: PictureZoom
    private var party = false
    private val partyTick = object : Runnable {
        override fun run() {
            val exo = player ?: return
            val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            PlaybackBus.listener?.onPartyTick(exo.currentPosition, duration, !exo.playWhenReady, exo.playbackState == Player.STATE_BUFFERING, exo.playbackParameters.speed)
            handler.postDelayed(this, 500)
        }
    }
    private val hideToast = Runnable { seekFlash.visibility = View.GONE }

    /** The page's watch party: plays, pauses and seeks with everyone, and says what's happening */
    fun control(json: String) {
        val exo = player ?: return
        val c = JSONObject(json)
        when (c.optString("cmd")) {
            "play" -> exo.play()
            "pause" -> exo.pause()
            "seek" -> goTo(c.optLong("ms"))
            "rate" -> exo.setPlaybackSpeed(c.optDouble("rate", 1.0).toFloat())
            "close" -> finishWith()
            "party" -> {
                val on = c.optBoolean("on")
                if (on != party) {
                    party = on
                    handler.removeCallbacks(partyTick)
                    if (on) handler.post(partyTick)
                }
                controls.party(on, c.optString("code"), c.optJSONArray("people")?.let { list -> (0 until list.length()).map { list.optString(it) } } ?: emptyList())
            }
            "toast" -> toast(c.optString("text"))
        }
    }
    private val sound = SoundMode()
    @Volatile private var subtitleDelayMs = 0L
    // Up next: what's after this episode, how long the card counts down (0: never), the card's state
    private var nextTitle = ""
    private var nextArt = ""
    private var upNextSeconds = 0
    private var upNextLeft = 0
    private var upNextDismissed = false
    /** Settings → Stop after: this card asks "Still watching?" and doesn't count down */
    private var upNextAsk = false
    // Settings → Screensaver: the picture dims after this long paused
    private var dim: View? = null
    private val screensaver = Runnable { dim?.animate()?.alpha(1f)?.setDuration(800)?.start() }
    private var statsOpened = false
    private lateinit var upNextCard: View
    private val upNextCount = object : Runnable {
        override fun run() {
            val exo = player ?: return
            if (upNextCard.visibility != View.VISIBLE) return
            if (exo.isPlaying) upNextLeft--
            findViewById<TextView>(R.id.up_next_count).text = upNextLeft.coerceAtLeast(0).toString()
            if (upNextLeft <= 0) finishWith(next = true, auto = true) else handler.postDelayed(this, 1000)
        }
    }

    private inner class Renderers : DefaultRenderersFactory(this) {
        // The TV's own DTS decoder (MediaTek's DSP) gives out stereo only, so a 5.1/7.1 DTS track
        // reached the Dolby Digital encoder as 2 channels. DTS and TrueHD go to FFmpeg instead,
        // which keeps every channel.
        init {
            setMediaCodecSelector { mime, secure, tunneling ->
                when (mime) {
                    androidx.media3.common.MimeTypes.AUDIO_DTS, androidx.media3.common.MimeTypes.AUDIO_DTS_HD,
                    androidx.media3.common.MimeTypes.AUDIO_DTS_EXPRESS, androidx.media3.common.MimeTypes.AUDIO_DTS_X,
                    androidx.media3.common.MimeTypes.AUDIO_TRUEHD -> emptyList()
                    else -> androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                }
            }
        }

        override fun buildTextRenderers(context: android.content.Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
            val own = ArrayList<Renderer>()
            super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, own)
            own.mapTo(out) { DelayedText(it) { subtitleDelayMs * 1000 } }
        }

        override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            TvAudioSink(DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false) // (Dialogue boost works on 16-bit sound)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(sound))
                .build())
    }

    private val phone get() = (getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType != Configuration.UI_MODE_TYPE_TELEVISION &&
        !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    private lateinit var clock: TextView
    private var showClock = true
    private lateinit var seekFlash: TextView
    private lateinit var loading: View
    private lateinit var loadingWords: TextView
    @Volatile private var busyUntil = 0L
    // What arrives from the source while the picture waits: whether the server has sent anything
    // yet (searchsrc can take a while to start a file it hasn't served lately), and how fast
    private val bytesIn = java.util.concurrent.atomic.AtomicLong()
    private var lastBytes = 0L
    private var lastBytesAt = 0L
    private var rate = 0.0 // bytes a second, smoothed
    private val fromsearchsrc by lazy {
        val st = try { JSONObject(intent.getStringExtra(EXTRA_STREAM) ?: "{}") } catch (_: Exception) { JSONObject() }
        Uri.parse(st.optString("url")).host.orEmpty().contains("searchsrc", true) || st.optString("url").contains("searchsrc", true) ||
            st.optString("provider").contains("searchsrc", true)
    }
    /** An streammount (feednet) file: cold like searchsrc, and its MKV may name its Cues only through a second SeekHead that Media3 does not follow, so a seek restarts at 0 unless EasyIndex reads the index (Bikram, 2026-12-08: "not able to generate thumbnail scrubbing") */
    private val fromstreammount by lazy {
        val st = try { JSONObject(intent.getStringExtra(EXTRA_STREAM) ?: "{}") } catch (_: Exception) { JSONObject() }
        Uri.parse(st.optString("url")).host.orEmpty().startsWith("streammount.", true)
    }
    private val received = object : androidx.media3.datasource.TransferListener {
        override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) { bytesIn.addAndGet(bytesTransferred.toLong()) }
        override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
    }

    /** "Waiting for the server…", then "Receiving 18 MB/s · 1.2 of 2.5 s ready" */
    private fun arrival(now: Long): String {
        val got = bytesIn.get()
        if (lastBytesAt > 0 && now > lastBytesAt) {
            val r = (got - lastBytes) * 1000.0 / (now - lastBytesAt)
            rate = if (rate == 0.0) r else rate * 0.6 + r * 0.4
        }
        lastBytes = got; lastBytesAt = now
        val exo = player ?: return ""
        val who = if (fromsearchsrc) "searchsrc" else "The server"
        if (got == 0L) return "$who is preparing the file…"
        val need = if (everReady) 5.0 else 2.5 // seconds the player wants before it plays (Media3's defaults)
        val ready = (exo.totalBufferedDuration / 1000.0).coerceAtMost(need)
        return "Receiving %.1f MB/s · %.1f of %.1f s ready".format(rate / 1_000_000, ready, need)
    }
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    /** The film's length once the player knows it, for [maker] (read off the main thread) */
    @Volatile private var lengthNow = 0L
    /** A film played from a link: the one reader every read of it goes through, and the scrub pictures made on this TV */
    private var reads: com.notdxbi.dxbi.tv.marquee.SourceReads? = null
    private var maker: com.notdxbi.dxbi.tv.marquee.ScrubMaker? = null
    /** An searchsrc film: played from the front at once, its index read on its own (EasyIndex); null for any other source */
    private var easy: EasyIndex? = null
    /** An searchsrc resume before the first picture: where it goes (ms), -1 when none (R7) */
    private var resumeTo = -1L
    /** An searchsrc seek waiting for its spot: where it goes and where it was asked from (ms), -1 when none */
    private var goingTo = -1L
    private var goingFrom = 0L
    private var goingSince = 0L
    /** The player was sent to [goingTo] at once (the index is in); it comes back to [goingFrom] if the spot is not there in a frame */
    private var goingSent = false
    /** The jump's early read stepped aside while the player waited for data; it goes again when the film plays */
    private var stepped = false
    /** The next seek is our own jump, not the viewer moving the timeline */
    private var jumping = false
    private var easyFirstPicture = false
    /** Debug builds: the next frame shown is a seek's first, logged with its own time (where the seek really landed) */
    @Volatile private var easyLanding = false
    /** A stream that says how to get its scrub pictures ([com.notdxbi.dxbi.tv.marquee.ScrubImages]), and whether playback has room for them now */
    private var images: com.notdxbi.dxbi.tv.marquee.ScrubImages? = null
    @Volatile private var roomNow = false
    @Volatile private var positionNow = 0L
    private var lastError: String? = null
    private var subsPicked = false
    private var currentStream: JSONObject? = null
    /** Which source is playing (the page's sourceKey), for the audio track picked last time */
    var sourceKey = ""
        private set
    private var audioRestored = false

    /** Live TV (Marquee): its channel list, banner and keys over this player; null for films and episodes */
    private var live: com.notdxbi.dxbi.tv.marquee.LiveOverlay? = null
    /** The tuned live source has shown its first picture */
    private var liveFramed = false

    /** How far a live channel is behind its live edge, in ms (0 at live) */
    private fun behindLive(): Long {
        val exo = player ?: return 0L
        val off = exo.currentLiveOffset.takeIf { it != C.TIME_UNSET } ?: return 0L
        val w = androidx.media3.common.Timeline.Window()
        if (exo.currentTimeline.isEmpty) return 0L
        exo.currentTimeline.getWindow(exo.currentMediaItemIndex, w)
        // where it aims to sit now (LiveCushion grows it on a stall): the cushion isn't "behind", only a pause or rewind is
        val target = LiveCushion.targetMs(exo) ?: w.liveConfiguration?.targetOffsetMs?.takeIf { it != C.TIME_UNSET } ?: 0L
        return (off - target).coerceAtLeast(0L)
    }

    /** Live: once a second, the cushion keeps its aim (LiveCushion.tick), and debug builds log it every 5 s */
    /** The stream plays as live (Live TV, or found live by [LiveCushion.isLive]): the cushion and live stats are on */
    private var streamLive = false

    private fun becameLive(exo: ExoPlayer) {
        streamLive = true
        LiveCushion.reset()
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live stream found in a film player: ${if (exo.isCurrentMediaItemLive) "no end in its playlist" else "no length, no seeking"}, host ${Uri.parse(playUrl).host}")
        (controls as? PlayerControls)?.liveBehind = ::behindLive
        handler.removeCallbacks(cushionTick)
        handler.postDelayed(cushionTick, 1_000)
        // a live event with other sources: they are checked quietly, and a clearly better one offered (as Live TV's copies)
        if (live == null && liveSources == null) com.notdxbi.dxbi.tv.marquee.Play.liveChoices()?.let { (list, at) ->
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live event with ${list.size} sources, playing source ${at + 1}")
            liveSources = com.notdxbi.dxbi.tv.marquee.LiveSources(this, findViewById(android.R.id.content), object : com.notdxbi.dxbi.tv.marquee.LiveSources.Host {
                override fun smoothMs() = LiveCushion.smoothMs()
                override fun now() = liveNow()
                override fun urls() = list.map { it.url }
                override fun heights() = list.map { it.res }
                override fun current() = at
                override fun switchTo(i: Int) {
                    com.notdxbi.dxbi.tv.marquee.Play.switchTo = list[i]
                    // a live event starts the new source at its live edge, not at this one's spot
                    finishWith(switch = true, positionMs = 0L)
                }
            }).also { it.newSource(); it.start() }
        }
    }

    /** OK went down on the offer: its release is eaten too */
    private var offerOkDown = false

    /** A live event's source checks (not Live TV's, which LiveOverlay holds) */
    private var liveSources: com.notdxbi.dxbi.tv.marquee.LiveSources? = null

    /** The playing source as the player has it: picture height, sound language, delivery */
    private fun liveNow(): com.notdxbi.dxbi.tv.marquee.LiveOverlay.Now {
        val exo = player
        val audio = exo?.currentTracks?.groups?.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
        val lang = audio?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).language } }
        return com.notdxbi.dxbi.tv.marquee.LiveOverlay.Now(exo?.videoFormat?.height?.takeIf { it > 0 }, lang ?: exo?.audioFormat?.language,
            (controls as? PlayerControls)?.liveDelivery())
    }

    private val cushionTick = object : Runnable {
        override fun run() {
            player?.let { LiveCushion.tick(it) }
            handler.postDelayed(this, 1_000)
        }
    }

    /**
     * Live TV subtitles (Bikram, 2026-12-03): live captions often run late, so a channel starts without them unless they
     * were turned on for it in the Subtitles menu; then its track in Settings' language, or one with no language tag
     * (many channels' copies carry none). Set before each tune, so a channel's own track is picked as it loads.
     */
    private fun liveSubtitles(exo: Player) {
        val id = live?.playing?.id ?: return
        // a channel's own pick wins; otherwise the right pane's "Always show subtitles" (off by default)
        val on = com.notdxbi.dxbi.tv.marquee.Store.liveSubsPicked(id) ?: com.notdxbi.dxbi.tv.marquee.Live.alwaysSubtitles
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !on)
            .setPreferredTextLanguage(com.notdxbi.dxbi.tv.marquee.Prefs.subtitleLanguage)
            .setSelectUndeterminedTextLanguage(on)
            .build()
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live subtitles ${if (on) "on" else "off"} for $id")
    }

    /** A subtitle track or Off was picked in the Subtitles menu: on Live TV, remembered for this channel */
    fun subtitlesPicked(shown: Boolean) {
        val id = live?.playing?.id ?: return
        com.notdxbi.dxbi.tv.marquee.Store.setLiveSubs(id, shown)
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live subtitles remembered ${if (shown) "on" else "off"} for $id")
    }

    private fun goLive() { player?.let { it.seekToDefaultPosition(); it.play() }; if (::controls.isInitialized) (controls as? PlayerControls)?.paint() }

    private val reportProgress = object : Runnable {
        override fun run() {
            report()
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }
    private val hideFlash = Runnable { seekFlash.visibility = View.GONE }

    // Skip intro / recap / credits: the episode's times (seconds; end -1 = to the end), whether dx.bi
    // skips by itself ("intro": intros and recaps, "all": credits too), and which were skipped already
    private class Segment(val type: String, val start: Double, val end: Double)
    private var segments: List<Segment> = emptyList()
    private var autoSkip = "off"
    private val autoSkipped = mutableSetOf<Segment>()
    private var showing: Segment? = null
    private lateinit var skipButton: TextView
    // A swarm played on the TV itself: how it's going, while the picture waits for it
    private var swarm = false
    private var waitingSince = 0L
    private var everReady = false
    private val swarmStatus = object : Runnable {
        override fun run() {
            // a dead source holds the screen while the Sources panel is up: nothing is loading
            if (deadHeld) { loading.visibility = View.GONE; handler.postDelayed(this, 700); return }
            val exo = player
            val waiting = exo == null || exo.playbackState == Player.STATE_BUFFERING || exo.playbackState == Player.STATE_IDLE
            // Any other stream: how long it has been waiting, so slow (an searchsrc start) can be
            // told from stuck (Back tries another source)
            val now = android.os.SystemClock.elapsedRealtime()
            if (!waiting) waitingSince = 0L else if (waitingSince == 0L) waitingSince = now
            val waited = if (waitingSince > 0L) (now - waitingSince) / 1000 else 0L
            val text: String? = null
            // any other stream: a quiet spinner in the middle, a word under it only when it's slow
            val spin = !swarm && waiting && (waited >= 1 || !everReady)
            loading.visibility = if (spin) View.VISIBLE else View.GONE
            if (spin && waited >= 2) arrival(now) else { lastBytesAt = 0; rate = 0.0 }  // keeps the rate fresh for the stats
            // just the spinner: no speed or amount downloaded under it (Bikram, 2026-11-28)
            loadingWords.text = ""
            loadingWords.visibility = if (loadingWords.text.isEmpty()) View.GONE else View.VISIBLE
            // never ready and nothing received in 90 s: it isn't coming, say so instead of spinning on
            if (!swarm && !everReady && waited >= 90 && bytesIn.get() == 0L && !closed) {
                finishWith(error = "The source didn't send anything in 90 s. Pick another source.")
                return
            }
            if (text != null) {
                seekFlash.text = text
                seekFlash.visibility = View.VISIBLE
            } else if (seekFlash.text.contains("peer") || seekFlash.text.startsWith("Finding") || seekFlash.text.startsWith("Buffering ·") || seekFlash.text.startsWith("Starting the stream")) {
                seekFlash.visibility = View.GONE
            }
            handler.postDelayed(this, 700)
        }
    }
    private val updateClock = object : Runnable {
        override fun run() {
            val exo = player
            if (exo != null) {
                val format = android.text.format.DateFormat.getTimeFormat(this@PlayerActivity)
                val left = if (exo.duration > 0) ((exo.duration - exo.currentPosition) / exo.playbackParameters.speed).toLong() else 0L
                val now = System.currentTimeMillis()
                clock.text = format.format(now) + if (left > 0) " · Ends at ${format.format(now + left)}" else ""
            }
            handler.postDelayed(this, 1000)
        }
    }
    private val checkSkip = object : Runnable {
        override fun run() {
            updateSkip()
            updateUpNext()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // debug builds: every main-thread message over 16 ms while the player is up and as it closes (tools/screens/tests/player-exit.sh)
        if (BuildConfig.DEBUG) com.notdxbi.dxbi.tv.marquee.MainWatch.watch(600_000)
        // Phones play full screen sideways, like Netflix (either way round), unless the viewer chose
        // dx.bi settings → Player → Turn with my phone; TVs stay landscape
        if (phone) requestedOrientation =
            if (getSharedPreferences("phone-cache", MODE_PRIVATE).getBoolean("playerTurns", false)) ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.player_view)
        clock = findViewById(R.id.clock)
        seekFlash = findViewById(R.id.seek_flash)
        run {
            val d = resources.displayMetrics.density
            loadingWords = TextView(this).apply {
                setTextColor(0xCCFFFFFF.toInt()); textSize = 14f
                gravity = android.view.Gravity.CENTER
                setPadding(0, (14 * d).toInt(), 0, 0)
                setShadowLayer(6f, 0f, 1f, Color.BLACK)
            }
            loading = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                visibility = View.GONE
                isClickable = false; isFocusable = false
                addView(android.widget.ProgressBar(this@PlayerActivity).apply {
                    isIndeterminate = true
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(0xE6FFFFFF.toInt())
                }, android.widget.LinearLayout.LayoutParams((52 * d).toInt(), (52 * d).toInt()))
                addView(loadingWords)
            }
            loadingWords.layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT)
            (seekFlash.parent as android.view.ViewGroup).addView(loading, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        }
        skipButton = findViewById(R.id.skip_button)
        skipButton.setOnClickListener { doSkip() }

        val stream = JSONObject(intent.getStringExtra(EXTRA_STREAM) ?: "{}")
        currentStream = stream
        // debug builds: what Stats for nerds names as From (tools/screens/tests/providers.sh)
        if (LogFile.debugLogging) Timber.tag("MarqueeProvider").d("stats from=${statsFrom(stream)}")
        // dx.bi for phones: its controls, gestures, small window and downloads (none in dx.bi TV)
        extras = Phone.player(host, stream)
        segments = stream.optJSONArray("skips")?.let { list ->
            (0 until list.length()).mapNotNull { i ->
                val o = list.optJSONObject(i) ?: return@mapNotNull null
                val type = o.optString("type")
                if (type !in setOf("intro", "recap", "credits")) return@mapNotNull null
                Segment(type, o.optDouble("start", 0.0), if (o.isNull("end")) -1.0 else o.optDouble("end", -1.0))
            }
        } ?: emptyList()
        autoSkip = stream.optString("autoSkip", "off")
        showClock = stream.optBoolean("clock", true)
        swarm = stream.optBoolean("swarm", false)
        deadAfterMs = stream.optLong("deadAfterMs", DEAD_AFTER_MS).takeIf { it > 0 } ?: DEAD_AFTER_MS
        // "plain": no words over the picture (title, details, button names): Marquee's player
        val plain = stream.optBoolean("plain", false)
        findViewById<TextView>(R.id.title).apply {
            text = stream.optString("title")
            if (plain) visibility = View.GONE
        }
        findViewById<TextView>(R.id.subtitle).apply {
            text = stream.optString("subtitle")
            visibility = if (plain || text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        if (plain) findViewById<View>(R.id.ctl_hint)?.tag = "plain"
        // the name at the top, between Back and the clock (and the episode under it)
        findViewById<TextView>(R.id.top_title_name)?.text = stream.optString("title")
        findViewById<TextView>(R.id.top_title_episode)?.apply {
            text = stream.optString("episode")
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        stream.optJSONObject("subtitleStyle")?.let { styleSubtitles(it) }

        val url = stream.optString("url")
        val isLive = stream.optBoolean("live", false)
        // live from the stream itself: a Live TV channel from the start, anything else once Media3 sees no end (streamLive)
        streamLive = isLive
        if (!isLive) LiveCushion.reset()
        sourceKey = stream.optString("sourceKey").ifEmpty { url.substringBefore('?') }
        titleKey = stream.optString("videoId").ifEmpty { stream.optString("infoId") }
        if (url.isEmpty()) {
            finishWith(error = "no stream address")
            return
        }

        // Addons can ask for headers on their links (Stremio's proxyHeaders)
        val headers = mutableMapOf<String, String>()
        stream.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.optString(k) } }
        // a link with its login in the address (searchsrc) sends it as a header (UrlLogin)
        val http = com.notdxbi.dxbi.tv.marquee.UrlLogin.on(OkHttpClient.Builder())
            .connectTimeout(20, TimeUnit.SECONDS)
            // a swarm's first bytes wait for its details and first pieces to come from peers
            .readTimeout(if (swarm) 150L else 30L, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        // (an addon's own User-Agent replaces ours: Media3 would send both)
        val ownAgent = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
        // searchsrc films, and with Settings > Early start on every other non-live film (clouddl, streammount): the picture first, the index on its own (EasyIndex)
        easy?.close()
        easy = if ((fromsearchsrc || fromstreammount || com.notdxbi.dxbi.tv.marquee.Prefs.earlyStart) && !isLive && !swarm && extras == null) EasyIndex(http, url, headers.toMutableMap().apply {
            if (!ownAgent) put("User-Agent", "dxbi-tv/${BuildConfigVersion.name(this@PlayerActivity)}") }) else null
        // one line per play (host only): whether this film starts early, for the checks
        Timber.tag(EasyIndex.TAG).i("early start ${if (easy != null) "on" else "off"} (${if (fromsearchsrc) "searchsrc" else if (fromstreammount) "streammount" else if (com.notdxbi.dxbi.tv.marquee.Prefs.earlyStart) "setting" else "setting off"}${if (isLive) ", live" else ""}) host ${Uri.parse(url).host}")
        val online = OkHttpDataSource.Factory(http)
            .setUserAgent(if (ownAgent) null else "dxbi-tv/${BuildConfigVersion.name(this)}")
            .setDefaultRequestProperties(headers)
            .setTransferListener(received)
        // A swarmio link is a redirect that swarmio works out with Real-cachesvc on every request,
        // and the player opens a file several times while starting (the header, then the index at
        // the end). Asking swarmio each time ran into its limit (429). So the link is followed
        // once, and the player reads the file's own address from then on.
        val resolved = java.util.concurrent.ConcurrentHashMap<String, Uri>()
        val addonHeaders = headers.toMap()
        val resolver = object : androidx.media3.datasource.ResolvingDataSource.Resolver {
            override fun resolveDataSpec(spec: androidx.media3.datasource.DataSpec): androidx.media3.datasource.DataSpec {
                val key = spec.uri.toString()
                if (!key.contains("/resolve/")) return spec
                resolved[key]?.let { return spec.withUri(it) }
                val asked = okhttp3.Request.Builder().url(key).header("Range", "bytes=0-0")
                for ((k, v) in addonHeaders) asked.header(k, v)
                if (!ownAgent) asked.header("User-Agent", "dxbi-tv/${BuildConfigVersion.name(this@PlayerActivity)}")
                val req = asked.build()
                http.newCall(req).execute().use { r ->
                    if (r.code == 429) throw androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(429, r.message, null, r.headers.toMultimap(), spec, ByteArray(0))
                    val final = Uri.parse(r.request.url.toString())
                    if (r.isSuccessful && final.toString() != key) resolved[key] = final
                    return if (r.isSuccessful) spec.withUri(final) else spec
                }
            }
        }
        val once = androidx.media3.datasource.ResolvingDataSource.Factory(com.notdxbi.dxbi.tv.marquee.YtChunks(online), resolver)
        // a link that opens to Real-cachesvc's "this file is gone" clip is a dead source: it says so (see DeadWatch)
        val inner = extras?.dataSource(once) ?: once
        // a stream that names its manifest type (a plugin's DASH or HLS) opens with a small manifest: never judged by size
        val mainUri = if (stream.optString("manifestType").isNotEmpty()) Uri.EMPTY else Uri.parse(url)
        // a DASH manifest whose ContentProtection names its scheme by a UUID without dashes (Hulu's) is mended before parsing
        val dashUri = if (stream.optString("manifestType") == "dash") Uri.parse(url) else Uri.EMPTY
        val dataSource = androidx.media3.datasource.DataSource.Factory { DashUuidFix(DeadWatch(inner.createDataSource(), mainUri) { early() }, dashUri) }
        // A film played from a link: this TV makes its scrub pictures itself, reading the film on a second connection that
        // always gives way to playback (SourceReads). Not made: live TV, and our library's films (they have their own
        // pictures); a stream that is not one file cannot be read that way. Each film not made says why in the log.
        val film = Uri.parse(url)
        val path = film.path.orEmpty().lowercase()
        val noMaker = when {
            isLive -> "live TV"
            stream.optJSONObject("scrub") != null -> "the stream says how to get its pictures"
            com.notdxbi.dxbi.tv.marquee.ScrubThumbs.isLibrary(url) -> "a library film, it has its own pictures"
            extras != null -> "played by another player"
            swarm -> "a swarm read by this TV, not a link"
            film.scheme != "http" && film.scheme != "https" -> "not an http link"
            stream.optString("manifestType").isNotEmpty() || path.endsWith(".m3u8") || path.endsWith(".mpd") -> "a stream in pieces (HLS or DASH), not one file"
            stream.optString("audioUrl").isNotEmpty() -> "sound and picture in separate files"
            else -> null
        }
        if (noMaker != null) Timber.tag(com.notdxbi.dxbi.tv.marquee.SourceReads.TAG).i("skipped: $noMaker")
        else {
            // its own calls, so cutting them never touches playback's; one connection kept open between its reads
            val scrubHttp = http.newBuilder().dispatcher(okhttp3.Dispatcher()).connectionPool(okhttp3.ConnectionPool(1, 30, TimeUnit.SECONDS)).build()
            val scrubOnline = OkHttpDataSource.Factory(scrubHttp)
                .setUserAgent(if (ownAgent) null else "dxbi-tv/${BuildConfigVersion.name(this)}")
                .setDefaultRequestProperties(headers)
            reads = com.notdxbi.dxbi.tv.marquee.SourceReads(dataSource, androidx.media3.datasource.ResolvingDataSource.Factory(scrubOnline, resolver),
                // a hold cancels the read in flight but keeps the connection: a new TLS handshake costs this TV's CPU
                cut = { scrubHttp.dispatcher.cancelAll() },
                // closing the sockets can wait on the network: never on the main thread, so leaving the player doesn't
                shut = { kotlin.concurrent.thread(name = "marquee-scrub-shut") { scrubHttp.dispatcher.cancelAll(); scrubHttp.connectionPool.evictAll(); scrubHttp.dispatcher.executorService.shutdown() } })
        }
        // A host that answers 429 (too many requests: Real-cachesvc when it's busy) is asked again
        // after 2, 4, 8 and 16 s, and said so on screen; after that the error shows instead of a
        // spinner that never ends
        val errors = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val code = (info.exception as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                if (code == 429) {
                    busyUntil = android.os.SystemClock.elapsedRealtime() + 20_000
                    return if (info.errorCount <= 4) 2000L shl (info.errorCount - 1) else C.TIME_UNSET
                }
                // before the first picture every load error is final: the source is dead, Play tries the next one (a subtitle
                // file failing is not the film failing: it keeps the default retries)
                if (early() && info.mediaLoadData.trackType != C.TRACK_TYPE_TEXT) return C.TIME_UNSET
                // a dead source (streammount's "none playable", a 404 or 410, the failed-file clip) says so at once: no retries
                if (deadReason(info.exception) != null) return C.TIME_UNSET
                if (code != null && code in 400..499) return C.TIME_UNSET // a refused link won't start working by waiting
                return super.getRetryDelayMsFor(info)
            }
            override fun getMinimumLoadableRetryCount(dataType: Int) = 5
        }

        // The TV's own decoders first, falling back to software ones when a format isn't supported
        val renderers = Renderers()
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        // The TV has one hardware decoder for 4K. A Live TV channel still playing behind Marquee's pages
        // holds it, and a film or episode then fails over to a software decoder that can't play 4K, so the
        // player closes. The channel lets go of it first; it starts again, at live, when you come back to it.
        // (a sports game opened like a channel is not Live TV: the channel behind lets go of the decoder for it too)
        val sportsGame = stream.optString("sportsGame").ifEmpty { null }
        if (isLive && sportsGame == null) liveOne = java.lang.ref.WeakReference(this) else liveOne?.get()?.takeIf { it !== this }?.yieldDecoder()

        val exo = ExoPlayer.Builder(this, renderers)
            .setLoadControl(StreamBuffer.make(this, isLive))
            // the stats panel's measured bitrates count samples as they're read (Bitrates)
            // (every subtitle track kept loaded, so picking one doesn't stop the picture: KeepText)
            .setMediaSourceFactory(KeepTextFactory(DefaultMediaSourceFactory(dataSource, Bitrates.factory(androidx.media3.extractor.DefaultExtractorsFactory().let { f -> easy?.extractors(f) ?: f })).setLoadErrorHandlingPolicy(errors).also { Bitrates.reset() }))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(SEEK_STEP_MS)
            .setSeekForwardIncrementMs(SEEK_STEP_MS)
            .build()
        player = exo
        playerView.player = exo
        subSource = dataSource
        overlay?.release()
        overlay = playerView.subtitleView?.let { SubOverlay(exo, it) { subtitleDelayMs } }
        val accent = try { Color.parseColor(stream.optString("accent")) } catch (_: Exception) { Color.parseColor("#E50914") }
        zoom = PictureZoom(playerView)
        subtitlesOnScreen()
        val next = stream.optJSONObject("next")
        nextTitle = next?.optString("title").orEmpty()
        nextArt = next?.optString("thumbnail").orEmpty()
        upNextSeconds = if (next == null) 0 else stream.optString("upNext", "10").toIntOrNull() ?: 0
        upNextAsk = stream.optBoolean("upNextAsk", false)
        dim = View(this).apply { setBackgroundColor(0xE6000000.toInt()); alpha = 0f; isClickable = false; isFocusable = false }
        (window.decorView as android.view.ViewGroup).addView(dim, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        upNextCard = findViewById(R.id.up_next)
        // debug builds: every focus change in the player, for the emulator tests (tools/screens/tests)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, v -> Timber.tag("MarqueeFocus").i("focus " + focusName(v)) }
        controls = extras?.controls(exo, sound, zoom, accent, next != null, showClock)
            ?: PlayerControls(this, playerView, exo, sound, zoom, ::shiftSubtitles, accent, clock.takeIf { showClock }, next != null || isLive, ::seek, { PlaybackBus.listener?.onPartyLeave() }) { go -> if (isLive && go) goLive() else finishWith(next = go) }
        // Sources: for a film or episode only (a trailer or a live channel has none to pick)
        if (isLive || stream.optString("videoId").isEmpty()) findViewById<View>(R.id.ctl_sources)?.visibility = View.GONE
        if (isLive) {
            (controls as? PlayerControls)?.liveBehind = ::behindLive
            // Live TV: the end button reads LIVE (Bikram, 2026-12-03)
            findViewById<View>(R.id.ctl_next)?.visibility = View.GONE
            findViewById<View>(R.id.ctl_live)?.visibility = View.VISIBLE
            findViewById<View>(R.id.ctl_restart)?.visibility = View.GONE
            (controls as? PlayerControls)?.info = { live?.info() }
        } else {
            val type = stream.optString("infoType"); val id = stream.optString("infoId")
            if (id.isNotEmpty()) (controls as? PlayerControls)?.info = { com.notdxbi.dxbi.tv.marquee.Play.info(type, id, stream.optString("videoId"), stream.optString("infoPoster"), stream.optString("title")) }
        }
        // Jellyfin/Emby films: their own pictures for scrubbing, read once in the background (memory only).
        // Films from a link: made on this TV (ScrubMaker), or the set a Marquee server already holds for the title
        // every seek the timeline makes waits for its spot on an searchsrc film (goTo)
        (controls as? PlayerControls)?.seekTo = { goTo(it) }
        // Nerd tools > Connection: the end index's state (searchsrc films only)
        (controls as? PlayerControls)?.endIndex = { easy?.let { if (it.ready) "Ready" else if (it.missing) "None in file" else "Waiting" } }
        if (!isLive) (controls as? PlayerControls)?.let { c ->
            val scrubKey = stream.optString("scrubKey")
            val r = reads
            val hint = stream.optJSONObject("scrub")
            if (r != null) {
                val make = { maker = com.notdxbi.dxbi.tv.marquee.ScrubMaker(r, Uri.parse(url), scrubKey, stream.optString("scrubTitle"), { lengthNow }, { positionNow },
                    { t -> runOnUiThread { if (!closed) c.thumbs = t } }, { why -> runOnUiThread { c.makerProgress = null; c.makerNote = if (why.startsWith("Dolby Vision")) "Not made: $why" else "Failed: $why" } },
                    // debug builds: the emulator tests shorten how often the pictures made so far go to the server
                    stream.optLong("scrubPartMs", 0).takeIf { BuildConfig.DEBUG && it > 0 } ?: com.notdxbi.dxbi.tv.marquee.ScrubMaker.PART_EVERY_MS)
                    .also { m -> c.makerProgress = { m.shown }; m.start() } }
                // searchsrc: the final index is not available yet: no scrub pictures until it is (they would read the same cold file)
                val e = easy
                if (e != null && !e.ready) {
                    c.makerNote = WAITING_INDEX; c.barNote = WAITING_INDEX
                    EasyIndex.log("scrub pictures: $WAITING_INDEX")
                    e.whenIndexed { runOnUiThread { if (!closed && maker == null) { c.makerNote = null; c.barNote = null; EasyIndex.log("scrub pictures: started, the index is in"); make() } } }
                } else make()
                // the first press on the timeline: a seek is coming, playback gets the line now
                c.onScrub = { r.hold("the timeline is being moved") }
                gateReads(exo, r, c)
            } else if (hint != null && extras == null) {
                // the stream says how to get its pictures (a stream this TV cannot read, marquee-server docs/plugins.md)
                val (m, why) = com.notdxbi.dxbi.tv.marquee.ScrubImages.of(hint, scrubKey, stream.optString("scrubTitle"), { lengthNow }, { positionNow }, { roomNow },
                    { t -> runOnUiThread { if (!closed) c.thumbs = t } }, { why -> runOnUiThread { c.makerProgress = null; c.makerNote = "Failed: $why" } },
                    stream.optLong("scrubPartMs", 0).takeIf { BuildConfig.DEBUG && it > 0 } ?: com.notdxbi.dxbi.tv.marquee.ScrubMaker.PART_EVERY_MS)
                if (m == null) {
                    Timber.tag(com.notdxbi.dxbi.tv.marquee.SourceReads.TAG).i("skipped: $why")
                    c.makerNote = "Not made: $why"
                    Timber.tag(com.notdxbi.dxbi.tv.marquee.SourceReads.TAG).i("scrubbing rows: ${c.scrubbingRows().let { "${it.first} | ${it.second}" }}")
                } else {
                    images = m
                    c.makerProgress = { m.progress }
                    m.start()
                    gateImages(exo, c)
                }
            } else {
                noMaker?.let { c.makerNote = "Not made: $it"; Timber.tag(com.notdxbi.dxbi.tv.marquee.SourceReads.TAG).i("scrubbing rows: ${c.scrubbingRows().let { "${it.first} | ${it.second}" }}") }
                lifecycleScope.launch { com.notdxbi.dxbi.tv.marquee.ScrubThumbs.load(url)?.let { c.thumbs = it } }
            }
        }
        PlaybackBus.player = this
        extras?.started(exo, controls)
        fitControls()
        findViewById<View>(R.id.up_next_play).setOnClickListener { finishWith(next = true) }
        findViewById<View>(R.id.up_next_cancel).setOnClickListener {
            upNextDismissed = true
            hideUpNext()
        }

        // Subtitles start in Stremio's subtitle language (Settings → Player) when dx.bi's "Subtitles when
        // a video starts" is on: the page sends that language, and marks the subtitle file to start
        // with. Off (dx.bi's default, like Netflix): pick one from the subtitles button.
        // Files with several audio tracks (dual-audio releases) start in Stremio's audio language
        // (Settings → Player), when they have it
        val audioLanguage = stream.optString("audioLanguage").ifEmpty { null }
        val subtitleLanguage = stream.optString("subtitleLanguage").ifEmpty { null }
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(subtitleLanguage)
            .setSelectUndeterminedTextLanguage(false)
            .apply { if (audioLanguage != null) setPreferredAudioLanguage(audioLanguage) }
            // Settings → Subtitles: Off starts none, not even forced ones
            .apply { if (stream.optBoolean("subsOff")) setIgnoredTextSelectionFlags(C.SELECTION_FLAG_FORCED or C.SELECTION_FLAG_DEFAULT) }
            .build()
        if (com.notdxbi.dxbi.tv.marquee.Prefs.nightMode) sound.mode = SoundMode.MODES.first { it.label == "Night mode" }

        val subtitles = mutableListOf<MediaItem.SubtitleConfiguration>()
        stream.optJSONArray("subtitles")?.let { list ->
            for (i in 0 until list.length()) {
                val s = list.optJSONObject(i) ?: continue
                val subUrl = s.optString("url").takeIf { it.isNotEmpty() } ?: continue
                subtitles += MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
                    .setId((extras?.subtitleId(s.optString("source", "addon"), i) ?: "start-$i").also { subIds[subUrl] = it })
                    .setMimeType(s.optString("mime").ifEmpty { subtitleMime(subUrl) })
                    .setLanguage(s.optString("lang").ifEmpty { null })
                    .setLabel(s.optString("label").ifEmpty { s.optString("lang") })
                    .setSelectionFlags(if (s.optBoolean("start")) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
        }

        // a plugin stream (marquee-server docs/plugins.md) may be DASH with a Widevine licence URL;
        // the TV's own Widevine decrypts it
        drm = drmOf(stream)
        mime = if (stream.optString("manifestType") == "dash") androidx.media3.common.MimeTypes.APPLICATION_MPD else null
        val item = MediaItem.Builder()
            .setUri(Uri.parse(url))
            .setLiveConfiguration(LiveCushion.config())
            .setMimeType(mime)
            .setDrmConfiguration(drm)
            .setSubtitleConfigurations(subtitles)
            .build()
        // kept for "Find more subtitles", which adds to the list and reloads the video where it is
        playUrl = url
        subConfigs.clear(); subConfigs.addAll(subtitles)
        addedSubs.clear(); parsedSubs.clear(); overlay?.hide()
        subSeen.clear(); stream.optJSONArray("subtitles")?.let { l -> for (i in 0 until l.length()) subSeen += l.optJSONObject(i)?.optString("url").orEmpty() }
        subSearch = stream.optJSONArray("subtitleSearch")
        separateAudio = stream.optString("audioUrl").isNotEmpty()
        val startMs = stream.optLong("startMs", 0L).coerceAtLeast(0L)
        val audioUrl = stream.optString("audioUrl")
        if (audioUrl.isNotEmpty()) {
            // picture and sound from separate addresses (YouTube trailers), played together
            val factory = DefaultMediaSourceFactory(dataSource).setLoadErrorHandlingPolicy(errors)
            // a trailer with dubs: every sound track, the original first, named in the Audio list by its place
            val tracks = stream.optJSONArray("audioTracks")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            audioLabels = tracks.map { it.optString("label") }
            val sounds = tracks.map { it.optString("url") }.ifEmpty { listOf(audioUrl) }
            exo.setMediaSource(androidx.media3.exoplayer.source.MergingMediaSource(
                factory.createMediaSource(item), *sounds.map { factory.createMediaSource(MediaItem.fromUri(Uri.parse(it))) }.toTypedArray()), startMs)
        } else if (!isLive && easy != null && startMs > 0) {
            // an early-start resume plays from the front at once; its first picture starts the jump (goTo), which plays on
            // here while the spot loads (Bikram, 2026-12-06: no straight jump when the index wins the race, it spun)
            resumeTo = startMs
            exo.setMediaItem(item, 0)
        } else if (!isLive) exo.setMediaItem(item, startMs)
        exo.addListener(object : Player.Listener {
            // one line per play when the first subtitle words reach the screen (no text, no address): screenshots
            // of a protected stream are black, so this is how a check can see subtitles showed
            private var cuesSeen = false
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                if (cuesSeen || cueGroup.cues.isEmpty()) return
                cuesSeen = true
                Timber.tag("MarqueeSubs").i("first subtitle cue shown: ${cueGroup.cues.size} line(s)")
            }
            override fun onPlaybackStateChanged(state: Int) {
                // a stream opened as a film (a sports event, a link) that has no end: live TV's cushion and stats from here
                if (!streamLive && state == Player.STATE_READY && LiveCushion.isLive(exo)) becameLive(exo)
                if (streamLive) LiveCushion.onState(exo, state)
                // a stall on a sports game's source after its picture showed (three in a minute move to the next source)
                if (live != null && liveFramed && state == Player.STATE_BUFFERING) live?.stalled()
                // debug builds: a sports game's player states, for sports-playback.sh S7 (stalls)
                if (BuildConfig.DEBUG && LogFile.debugLogging && stream.optString("sportsGame").isNotEmpty()) Timber.tag("MarqueeSportsLive").d("player state $state framed $liveFramed live ${live != null} at ${exo.currentPosition} ms")
                // debug builds, searchsrc: every wait for data after the first picture, for the emulator checks (a rebuffer)
                if (BuildConfig.DEBUG && easy != null && easyFirstPicture) EasyIndex.log("${if (state == Player.STATE_BUFFERING) "buffering" else if (state == Player.STATE_READY) "ready" else "state $state"} at ${exo.currentPosition} ms")
                // the player reached a seek's spot before a frame went by: it was ready, no banner, nothing more to wait for
                if (state == Player.STATE_READY && goingSent && goingTo >= 0) arrived()
                // searchsrc, after the first picture: while the film waits for data, the side reads step aside (EasyIndex.hold)
                easy?.takeIf { easyFirstPicture }?.let { e ->
                    if (state == Player.STATE_BUFFERING) {
                        e.hold = true
                        if (goingTo >= 0 && !goingSent && !stepped) { stepped = true; e.cancelEarly(); EasyIndex.log("the film is waiting: the jump's read steps aside") }
                    } else if (state == Player.STATE_READY) {
                        e.hold = false
                        if (stepped) {
                            stepped = false
                            val to = goingTo
                            if (to >= 0 && !goingSent) { EasyIndex.log("the film plays again: the jump's read goes again"); e.readAt(e.byteAt(to)) { runOnUiThread { spotAnswered(to) } } }
                        }
                    }
                }
                if (state == Player.STATE_READY) {
                    if (!streamLive) showRuntime(exo.duration)
                    // a file that is only a short clip of a longer title is Real-cachesvc's failed-file clip, whatever its address
                    if (early()) {
                        val len = exo.duration
                        val title = currentStream?.optLong("titleMs") ?: 0L
                        if (len != C.TIME_UNSET && len > 0 && len < 60_000 && title > len) { sourceDead("a ${len / 1000} s clip of a ${title / 60_000} min title"); return }
                        // nothing to draw (sound only): there is no first picture to wait for
                        if (exo.currentTracks.groups.isNotEmpty() && exo.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }) firstPicture()
                    }
                    everReady = true
                    exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { lengthNow = it }
                    // Settings → Stream stats overlay
                    if (!statsOpened && com.notdxbi.dxbi.tv.marquee.Prefs.statsOverlay) {
                        statsOpened = true
                        controls.show()
                        findViewById<View>(R.id.ctl_stats)?.let { it.post { it.performClick() } }
                    }
                }
                // a live channel that stops: its next copy takes over
                if (state == Player.STATE_ENDED && live != null) { if (exo.mediaItemCount > 0) live?.failed(); return }
                if (state == Player.STATE_ENDED) finishWith(ended = true, next = upNextSeconds > 0 && !upNextDismissed && !upNextAsk, auto = true)
            }

            // A subtitle switched on mid-line only shows from its next line: a seek to where we are
            // brings the current one up straight away
            override fun onTracksChanged(tracks: Tracks) {
                tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }?.let { g ->
                    (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { i ->
                        val f = g.getTrackFormat(i)
                        matchFrameRate(f.frameRate)
                        // HDR10, HLG or Dolby Vision: subtitles may be dimmed (Settings → Subtitles)
                        val hdr = f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || f.codecs?.startsWith("dv") == true ||
                            f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 || f.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG
                        if (LogFile.debugLogging) Timber.tag("MarqueeSubs").d("video hdr=$hdr transfer=${f.colorInfo?.colorTransfer} mime=${f.sampleMimeType}")
                        if (hdr != hdrVideo) { hdrVideo = hdr; subBase?.let { subStyle(it) } }
                    }
                }
                if (!audioRestored && tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                    audioRestored = true
                    if (audioLabels.isNotEmpty()) tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.mediaTrackGroup.id.startsWith("1:") }?.let { g ->
                        // a trailer starts on its original sound (source 1), whatever the player would have picked
                        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, 0)).build()
                    }
                    else if (AudioMemory.has(this@PlayerActivity, sourceKey)) AudioMemory.restore(this@PlayerActivity, sourceKey, exo, tracks)
                    else AudioMemory.preferDolby(exo, tracks)
                }
                pendingSub?.let { id -> if (selectSubtitle(id, tracks)) pendingSub = null }
                if (!subsPicked && tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) { subsPicked = true; pickStartSubtitle(tracks) }
                // (no seek to bring up the line on screen: a seek throws the buffer away and the stream
                // starts loading again, so a new subtitle just shows from its next line)
            }

            override fun onPlayerError(error: PlaybackException) {
                live?.let { l ->
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { exo.seekToDefaultPosition(); exo.prepare(); return }
                    Timber.tag("MarqueeLive").w("live player error ${error.errorCodeName}: ${error.cause?.javaClass?.simpleName}")
                    // an HLS playlist whose link has no .m3u8 is read as one file and refused: it plays as HLS (Cube, 2026-12-07)
                    val now = exo.currentMediaItem?.localConfiguration
                    if (error.cause is androidx.media3.exoplayer.source.UnrecognizedInputFormatException && now != null && now.mimeType == null) {
                        LiveCushion.hlsLinks += now.uri.toString().substringBefore('?'); l.retrying(); exo.setMediaItem(LiveCushion.item(now.uri.toString())); exo.prepare(); return
                    }
                    if (!l.failed()) exo.stop()
                    return
                }
                lastError = describe(error)
                // a dead source: no other app, no waiting; Play marks it and tries the next one
                // (a film or episode that already showed a picture is not dead: an error then keeps its retries and says why it stopped)
                if (!judged() || !firstFrameSeen) deadReason(error)?.let { sourceDead(it); return }
                // A phone: a format this player can't handle may play in another app. Handed on, it
                // closes without an error (the page would otherwise move on to another stream)
                if (!swarm && cantHandle(error) && Phone.offerOtherApp(this@PlayerActivity, stream, lastError ?: "") { elsewhere ->
                        finishWith(error = if (elsewhere) null else lastError)
                    }) return
                // anything that fails before the first picture (an HTTP error, a reset, bytes the decoder can't use) is dead
                if (early()) { sourceDead(lastError ?: "failed before the picture"); return }
                finishWith(error = lastError)
            }

            // a seek before the first picture starts the wait again
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                // the viewer moved the timeline while the resume's spot loads: it stays where they put it (R7)
                if (reason == Player.DISCONTINUITY_REASON_SEEK) { if (!jumping && goingTo >= 0) cancelWait("another seek"); jumping = false }
                if (BuildConfig.DEBUG && easy != null) { EasyIndex.log("position ${oldPosition.positionMs} -> ${newPosition.positionMs} ms (reason $reason)"); easyLanding = true }
                if (reason == Player.DISCONTINUITY_REASON_SEEK && early()) armDeadWatch()
                // the film was moved: playback needs the line at once
                if (reason == Player.DISCONTINUITY_REASON_SEEK) reads?.hold("seek")
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) { extras?.changed() }
            override fun onRenderedFirstFrame() {
                firstPicture()
                easyPicture()
                // a film or episode's first picture: Play says "Playing ..." after a fallback, and the source is not dead
                if (!isLive && stream.optString("videoId").isNotEmpty()) { note("first frame at ${player?.currentPosition} ms"); PlaybackBus.listener?.onFirstFrame() }
                if (isLive && LogFile.debugLogging) Timber.tag("MarqueeLive").d("live first frame at ${android.os.SystemClock.uptimeMillis()}")
                if (isLive) { liveFramed = true; live?.pictured() }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                extras?.changed()
                handler.removeCallbacks(screensaver)
                dim?.animate()?.cancel()
                dim?.alpha = 0f
                val min = com.notdxbi.dxbi.tv.marquee.Prefs.screensaverMin
                if (!isPlaying && min > 0 && exo.playbackState == Player.STATE_READY) handler.postDelayed(screensaver, min * 60_000L)
            }
        })
        if (isLive) {
            playerView.setKeepContentOnPlayerReset(true)
            live = com.notdxbi.dxbi.tv.marquee.LiveOverlay(this, findViewById(android.R.id.content), object : com.notdxbi.dxbi.tv.marquee.LiveOverlay.Host {
                override fun pictureShown() = liveFramed
                override fun play(url: String, title: String) {
                    liveFramed = false
                    if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live tune $title at ${android.os.SystemClock.uptimeMillis()}")
                    findViewById<TextView>(R.id.top_title_name)?.text = title
                    // A fresh decoder for every channel: the TV's decoder, reused across a change of
                    // resolution (SD to HD), kept the old picture frozen while the new sound played.
                    // stop() releases it; the last frame stays up until the new channel's first one.
                    exo.stop()
                    liveSubtitles(exo)
                    exo.setMediaItem(LiveCushion.item(url))
                    LiveCushion.reset()
                    exo.prepare()
                    exo.playWhenReady = true
                    handler.removeCallbacks(cushionTick)
                    handler.postDelayed(cushionTick, 1_000)
                }
                override fun behindMs() = behindLive()
                override fun smoothMs() = LiveCushion.smoothMs()
                override fun now() = liveNow()
                override fun showMenu() { controls.show() }
                override fun showInfo() { controls.showInfo() }
                override fun leave() { finishWith() }
                override fun browse(key: String) {
                    // a sports game: a page picked from the side menu opens over Home, the game stops
                    if (sportsGame != null) {
                        startActivity(android.content.Intent(this@PlayerActivity, com.notdxbi.dxbi.tv.marquee.HomeActivity::class.java).putExtra("page", key).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        finishWith(); return
                    }
                    // Home, Movies, Settings and the rest stop and unload Live TV (Bikram, 2026-12-03); only Live's own
                    // guide and channel list keep it playing. Back to Live rebuilds this page and tunes in at live.
                    unloadLive()
                    com.notdxbi.dxbi.tv.marquee.Live.goTo = key
                    startActivity(android.content.Intent(this@PlayerActivity, com.notdxbi.dxbi.tv.marquee.LiveHomeActivity::class.java))
                    @Suppress("DEPRECATION") overridePendingTransition(0, 0)
                }
                override fun flash(text: String) {
                    seekFlash.text = text
                    seekFlash.visibility = View.VISIBLE
                    handler.removeCallbacks(hideFlash)
                    handler.postDelayed(hideFlash, 3_000)
                }
            }, sportsStart = sportsGame).also { it.start() }
        } else {
            exo.prepare()
            exo.playWhenReady = true
            easy?.start()
            if (BuildConfig.DEBUG && easy != null) exo.setVideoFrameMetadataListener { pts, _, _, _ -> if (easyLanding) { easyLanding = false; EasyIndex.log("seek landed: first frame shown is ${pts / 1000} ms") } }
            armDeadWatch()
        }
        handler.postDelayed(reportProgress, PROGRESS_INTERVAL_MS)
        if (showClock) handler.post(updateClock)
        handler.postDelayed(checkSkip, 500)
        handler.post(swarmStatus)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // Back closes an open panel, then hides the controls, then leaves the player (the position is kept)
            override fun handleOnBackPressed() {
                if (controls.closePanel()) return
                if (controls.visible) { controls.hide(); return }
                // a seek waiting for its spot, its banner the only thing left on screen: Back stays here (a second Back leaves as usual)
                if (goingTo >= 0) { cancelWait("Back"); return }
                // a Back meant for the controls that lands just after they hid on their own does nothing
                // (Bikram, 2026-11-27: like a TOTP code's grace window); a second Back leaves as usual
                if (controls.hiddenAt != graceUsed && android.os.SystemClock.uptimeMillis() - controls.hiddenAt < BACK_GRACE_MS) { graceUsed = controls.hiddenAt; return }
                if (live?.back() == true) return
                if (liveSources?.offering == true) { liveSources?.stay(); return }
                finishWith()
            }
        })
    }

    /**
     * With the controls hidden, the remote works like Netflix's: left/right skip 10 seconds, OK
     * pauses or plays. With the controls showing, the arrows move between them as usual.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            Timber.tag("MarqueeFocus").i("key ${event.keyCode} on " + focusName(currentFocus) + (if (::controls.isInitialized) " controls=${controls.visible} panel=${controls.panelOpen}" else ""))
        val exo = player ?: return super.dispatchKeyEvent(event)
        // any key wakes the screen from the screensaver (and the key does nothing else)
        if ((dim?.alpha ?: 0f) > 0f) {
            if (event.action == KeyEvent.ACTION_UP) {
                dim?.animate()?.cancel(); dim?.alpha = 0f
                if (!exo.isPlaying) handler.postDelayed(screensaver, com.notdxbi.dxbi.tv.marquee.Prefs.screensaverMin * 60_000L)
            }
            return true
        }
        live?.let { l -> if (::controls.isInitialized && !controls.visible && !controls.panelOpen && l.key(event)) return true }
        // a live event's "Better source found": OK switches (Back stays, below)
        val okKey = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER
        if (okKey && event.action == KeyEvent.ACTION_UP && offerOkDown) { offerOkDown = false; return true }
        liveSources?.takeIf { okKey && it.offering && ::controls.isInitialized && !controls.visible && !controls.panelOpen }?.let { ls ->
            if (event.action == KeyEvent.ACTION_DOWN) { offerOkDown = true; if (event.repeatCount == 0) ls.accept() }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { exo.playWhenReady = !exo.playWhenReady; controls.show(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { exo.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { exo.pause(); controls.show(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seek(+1); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seek(-1); return true }
            }
            // OK presses Skip while it's up (and the controls aren't)
            if (showing != null && !controls.visible && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) {
                doSkip()
                return true
            }
            if (controls.panelKey(event.keyCode)) return true
            if (controls.visible) controls.poke()
            // The up next card's buttons take the remote
            if (upNextCard.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
            if (!controls.visible) {
                when (event.keyCode) {
                    // Left/Right bring up the timeline and move along it (faster the longer they're held);
                    // the key goes on to the timeline, which takes it from here
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> { controls.scrub(); return super.dispatchKeyEvent(event) }
                    // OK shows the info card: the controls with Info open (Bikram, 2026-12-03 9:51 AM PT)
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { controls.showInfo(); return true }
                    // Up and Down bring the controls up (pause from their play button, or the remote's play/pause key)
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { controls.show(); return true }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun focusName(v: View?): String =
        if (v == null) "none" else if (v.id != View.NO_ID) try { resources.getResourceEntryName(v.id) } catch (_: Exception) { v.javaClass.simpleName } else v.javaClass.simpleName

    private fun segmentEnd(s: Segment, durationMs: Long): Long =
        if (s.end < 0) durationMs else (s.end * 1000).toLong()

    private fun updateSkip() {
        val exo = player ?: return
        val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: return
        val now = exo.currentPosition
        // (not the last second of a part: pressing then would skip nothing)
        // (the up next card takes over from Skip credits)
        val seg = segments.firstOrNull { now >= (it.start * 1000).toLong() && now < segmentEnd(it, duration) - 1000 && !(it.type == "credits" && upNextSeconds > 0) }
        val auto = seg != null && (autoSkip == "all" || (autoSkip == "intro" && seg.type != "credits"))
        if (seg != null && auto && seg !in autoSkipped) {
            autoSkipped += seg
            doSkip(seg)
            return
        }
        if (seg == showing) return
        showing = seg
        if (seg == null) {
            skipButton.visibility = View.GONE
            return
        }
        skipButton.text = when (seg.type) {
            "intro" -> "Skip intro"
            "recap" -> "Skip recap"
            else -> "Skip credits"
        }
        skipButton.visibility = View.VISIBLE
        if (!controls.visible) skipButton.requestFocus()
    }

    private fun updateUpNext() {
        val exo = player ?: return
        if (upNextSeconds <= 0 || exo.duration == C.TIME_UNSET || exo.duration < 120_000) return
        val duration = exo.duration
        val credits = segments.firstOrNull { it.type == "credits" }?.let { (it.start * 1000).toLong() }?.takeIf { it > duration / 2 && it < duration }
        val at = credits ?: (duration - 30_000)
        if (exo.currentPosition < at - 2000) {
            upNextDismissed = false
            hideUpNext()
        } else if (exo.currentPosition >= at && !upNextDismissed && upNextCard.visibility != View.VISIBLE) {
            showUpNext()
        }
    }

    private fun showUpNext() {
        if (controls.visible) controls.hide()
        upNextLeft = upNextSeconds
        findViewById<TextView>(R.id.up_next_title).text = if (upNextAsk) "Still watching? Next: $nextTitle" else nextTitle
        findViewById<TextView>(R.id.up_next_count).text = if (upNextAsk) "?" else upNextLeft.toString()
        upNextCard.visibility = View.VISIBLE
        findViewById<View>(R.id.up_next_play).requestFocus()
        if (!upNextAsk) handler.postDelayed(upNextCount, 1000)
        if (nextArt.startsWith("https://")) kotlin.concurrent.thread(name = "dxbi-up-next-art") {
            val art = try { java.net.URL(nextArt).openStream().use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
            if (art != null) runOnUiThread { findViewById<ImageView>(R.id.up_next_art).setImageBitmap(art) }
        }
    }

    private fun hideUpNext() {
        if (upNextCard.visibility != View.VISIBLE) return
        upNextCard.visibility = View.GONE
        handler.removeCallbacks(upNextCount)
        playerView.requestFocus()
    }

    /** Moves the subtitles by [byMs] and returns where they are now */
    private fun shiftSubtitles(byMs: Long): Long {
        if (byMs != 0L) {
            // no seek to bring back the line on screen: a seek restarts the picture, and the new
            // timing shows from the next line (our own subtitles follow it straight away)
            subtitleDelayMs += byMs
        }
        return subtitleDelayMs
    }

    fun refit() = fitControls()

    private fun fitControls() {
        val config = resources.configuration
        controls.fit(config.screenWidthDp, config.orientation == Configuration.ORIENTATION_PORTRAIT)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::controls.isInitialized) fitControls()
    }

    private fun doSkip(seg: Segment? = showing) {
        val exo = player ?: return
        val s = seg ?: return
        val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: return
        goTo(segmentEnd(s, duration).coerceAtMost(duration))
        showing = null
        skipButton.visibility = View.GONE
        playerView.requestFocus()
    }

    private fun seek(direction: Int): Unit = seek(direction, SEEK_STEP_MS)

    private fun seek(direction: Int, stepMs: Long) {
        val exo = player ?: return
        val duration = exo.duration.takeIf { it != C.TIME_UNSET }
        val target = (exo.currentPosition + direction * stepMs).coerceAtLeast(0L).let { if (duration != null) it.coerceAtMost(duration) else it }
        goTo(target)
        // debug builds: where a skip aimed and where the player is 3 s later (tools/screens/tests/live-any.sh G3)
        if (LogFile.debugLogging) {
            Timber.tag("MarqueeSeek").d("skip from ${exo.currentPosition} to $target ms")
            handler.postDelayed({ player?.let { Timber.tag("MarqueeSeek").d("position ${it.currentPosition} ms") } }, 3_000)
        }
        // No pop-up: the controls come up with the timeline, which shows where it went
        if (::controls.isInitialized) controls.scrub()
    }

    // ---- searchsrc: every seek waits for its spot (Bikram, 2026-12-04) ----

    /**
     * Every seek goes here. Not searchsrc: straight there. searchsrc: the spot is read early while the film plays on;
     * a spot already in the player's buffer goes straight there. With the index in, the player goes at once too.
     * If the spot's first bytes (or, with the index in, the player) are not there within one frame of the video,
     * the banner says where it's going (the player is brought back here to play on) and the jump comes when they are.
     */
    private fun goTo(to: Long) {
        val exo = player ?: return
        val e = easy
        if (goingTo >= 0) cancelWait("a new seek")
        if (e == null) { exo.seekTo(to); return }
        val from = exo.currentPosition
        // already in the player's buffer: ready
        if (to >= from && to <= exo.bufferedPosition) { EasyIndex.log("seek to $to ms: in the buffer, straight there"); jumping = true; exo.seekTo(to); return }
        val byte = e.byteAt(to)
        if (byte < 0) { EasyIndex.log("seek to $to ms: no byte for it, straight there"); jumping = true; exo.seekTo(to); return }
        goingTo = to; goingFrom = from; goingSince = android.os.SystemClock.elapsedRealtime()
        goingSent = e.ready
        EasyIndex.log("seek to $to ms from $from ms: ${if (e.ready) "index in, the player goes now" else "final index not available yet, the spot is read first"}")
        e.readAt(byte) { runOnUiThread { spotAnswered(to) } }
        if (goingSent) { jumping = true; exo.seekTo(to) }
        handler.postDelayed(late, frameMs())
    }

    /** One frame of the video (its own frame rate); 0 when the player does not know it yet */
    private fun frameMs(): Long = player?.videoFormat?.frameRate?.takeIf { it > 0f }?.let { (1000f / it).toLong() } ?: 0L

    /** A frame went by and the spot is not there: the film plays on here, the banner says where it's going */
    private val late = Runnable {
        val exo = player ?: return@Runnable
        val to = goingTo
        if (closed || to < 0) return@Runnable
        if (goingSent) {
            if (exo.playbackState == Player.STATE_READY) { arrived(); return@Runnable }
            EasyIndex.log("the player is buffering at $to ms: back to $goingFrom ms while the spot is read")
            goingSent = false
            jumping = true
            exo.seekTo(goingFrom)
        }
        EasyIndex.log("banner: getting you to $to ms")
        showWait(to)
    }

    /** The spot's first bytes came: jump there (quick now: the server has it) */
    private fun spotAnswered(to: Long) {
        val exo = player ?: return
        if (closed || goingTo != to) return
        handler.removeCallbacks(late)
        val banner = waitShown
        EasyIndex.log("spot answered ${android.os.SystemClock.elapsedRealtime() - goingSince} ms after the seek: ${if (goingSent) "the player is there" else "jump to $to ms"}${if (banner) " (banner was up)" else " (no banner)"}")
        val sent = goingSent
        goingTo = -1; goingSent = false; stepped = false
        hideWait()
        if (!sent) { jumping = true; exo.seekTo(to) }
    }

    /** The player reached the spot itself, inside a frame */
    private fun arrived() {
        EasyIndex.log("the player reached $goingTo ms ${android.os.SystemClock.elapsedRealtime() - goingSince} ms after the seek (no banner)")
        handler.removeCallbacks(late)
        goingTo = -1; goingSent = false; stepped = false
        easy?.cancelEarly()
        hideWait()
    }

    /** Back (or another seek): the jump is off, the film plays on from here */
    private fun cancelWait(why: String) {
        if (goingTo < 0) return
        EasyIndex.log("seek to $goingTo ms cancelled: $why")
        handler.removeCallbacks(late)
        if (goingSent) { jumping = true; player?.seekTo(goingFrom) }
        goingTo = -1; goingSent = false; stepped = false
        easy?.cancelEarly()
        hideWait()
    }

    /** Whether the jump is shown on the timeline (the spot did not come within a frame) */
    private var waitShown = false

    private fun showWait(to: Long) { waitShown = true; if (::controls.isInitialized) controls.jump(to) }

    private fun hideWait() { if (!waitShown) return; waitShown = false; if (::controls.isInitialized) controls.jump(null) }

    /** Every first picture after a load; the film's first one starts an searchsrc resume that the index did not beat */
    private fun easyPicture() {
        val exo = player ?: return
        if (easy == null) return
        if (easyFirstPicture) { EasyIndex.log("picture at ${exo.currentPosition} ms"); return }
        easyFirstPicture = true
        EasyIndex.log("first picture at ${exo.currentPosition} ms")
        val to = resumeTo
        if (to < 0) return
        resumeTo = -1
        goTo(to)
    }

    private fun clockOf(ms: Long) = android.text.format.DateUtils.formatElapsedTime(ms / 1000)

    private fun toast(text: String) {
        seekFlash.text = text
        seekFlash.visibility = View.VISIBLE
        handler.removeCallbacks(hideToast)
        handler.postDelayed(hideToast, 3500)
    }

    private fun report() {
        if (live != null) return
        val exo = player ?: return
        val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        if (extras?.keep(exo.currentPosition, duration, ended = false) != true) PlaybackBus.listener?.onProgress(exo.currentPosition, duration, !exo.isPlaying)
    }

    // ---- Dead sources and the Sources panel ----
    /** The Sources panel is up over the video: the video plays on behind it, and Home-style pausing is off */
    private var overlayUp = false
    /** The source is dead and the Sources panel decides what plays; [deadFinal]: it was the last try (Play said so already) */
    private var deadHeld = false
    private var deadFinal = false

    /** The first picture is up: from here the source is not dead, whatever happens (an error keeps its retries) */
    private var firstFrameSeen = false
    private var deadAfterMs = DEAD_AFTER_MS

    /** A film or episode from Play (not Live TV, not a trailer): the dead-source rule judges it */
    private fun judged() = live == null && currentStream?.let { !it.optBoolean("live") && it.optString("videoId").isNotEmpty() } == true

    /** Judged, and no first picture yet: any failure now means the source is dead */
    private fun early() = judged() && !firstFrameSeen

    private fun firstPicture() {
        firstFrameSeen = true
        handler.removeCallbacks(deadWatchdog)
    }

    /** No first picture within [deadAfterMs] of the start (or of a seek before it): dead, however it is waiting */
    private val deadWatchdog = Runnable {
        if (closed || firstFrameSeen || deadHeld || !judged()) return@Runnable
        // the app is away or the viewer paused: nothing says the source is slow, look again later (the Sources panel is not away)
        if (!overlayUp && (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || player?.playWhenReady == false)) { armDeadWatch(); return@Runnable }
        sourceDead("no picture in ${deadAfterMs / 1000} s")
    }

    private fun armDeadWatch() {
        handler.removeCallbacks(deadWatchdog)
        // PROPOSED (change 4): an searchsrc file is not judged dead by the clock; a cold spot can take minutes (R7)
        if (early() && easy == null) handler.postDelayed(deadWatchdog, deadAfterMs)
    }

    private fun note(text: String) { if (LogFile.debugLogging) Timber.tag("MarqueeFallback").d(text) }

    /** The Sources button, and a last try found dead: the title page's Sources panel opens over the video */
    fun openSources() {
        if (closed || overlayUp || live != null) return
        val intent = com.notdxbi.dxbi.tv.marquee.Play.sourcesIntent(this) ?: return
        overlayUp = true
        note("sources panel opened")
        startActivity(intent)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /**
     * The source is dead: taken down, a fake, or Real-cachesvc's failed-file clip. No waiting, no retries.
     * It closes with the "dead" mark and Play tries the next source from this spot. The exceptions: the Sources panel
     * is up (it decides; closing under it would start another player over it), and the last try (Play has said so:
     * the player holds, nothing plays, and the panel opens so a source is picked).
     */
    private fun sourceDead(why: String) {
        if (closed || deadHeld) return
        val host = try { Uri.parse(playUrl).host } catch (_: Exception) { null }
        note("dead: $why (${host ?: "?"})")
        when {
            overlayUp -> { deadHeld = true; deadFinal = false }
            currentStream?.optBoolean("lastTry") == true -> {
                deadHeld = true; deadFinal = true
                PlaybackBus.listener?.onDeadFinal()
                openSources()
            }
            else -> finishWith(error = lastError, dead = true)
        }
    }

    /**
     * Says when scrub pictures may read the film ([SourceReads]), four times a second. Playback needs the line while it
     * is not ready (starting, a seek, a stall), while the timeline is being moved, and while less than half of what the
     * buffer can hold is in it. The line is given back only once the buffer is full again (Load ahead less a second, or
     * the memory cap, or the film's end), seen twice running. While the film is paused the line is the maker's whatever the
     * buffer holds (a stream too big to fill the buffer still gets its pictures); playing again takes it back at once
     * unless the buffer is full.
     */
    /**
     * For [images]: pictures are fetched only while playback is ready with buffer to spare (half its target ahead, or to
     * the end), and never while the timeline is being moved. Also keeps [positionNow] for the order pictures come in.
     */
    private fun gateImages(exo: ExoPlayer, c: PlayerControls) {
        var rowKind = ""
        val digits = Regex("\\d+")
        val tick = object : Runnable {
            override fun run() {
                if (closed) return
                positionNow = exo.currentPosition
                val length = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
                val toEnd = length > 0 && exo.bufferedPosition >= length - 1000
                roomNow = exo.playbackState == Player.STATE_READY && !c.scrubbing && (toEnd || exo.totalBufferedDuration >= StreamBuffer.maxMs / 2)
                // what the stats line says about the pictures, in the log each time its wording changes (as for ScrubMaker)
                val row = c.scrubbingRows().let { "${it.first} | ${it.second}" }
                val kind = row.replace(digits, "#")
                if (kind != rowKind) { rowKind = kind; Timber.tag(com.notdxbi.dxbi.tv.marquee.SourceReads.TAG).i("scrubbing rows: $row") }
                handler.postDelayed(this, 500)
            }
        }
        handler.post(tick)
    }

    private fun gateReads(exo: ExoPlayer, r: com.notdxbi.dxbi.tv.marquee.SourceReads, c: PlayerControls) {
        var full = 0
        var waitTicks = 0
        var rowKind = ""
        val digits = Regex("\\d+")
        var byPause = false
        val tick = object : Runnable {
            override fun run() {
                if (closed) return
                positionNow = exo.currentPosition
                val ahead = exo.totalBufferedDuration
                val target = StreamBuffer.maxMs
                val length = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
                val toEnd = length > 0 && exo.bufferedPosition >= length - 1000
                // a big film fills the memory cap before it reaches Load ahead: full is then what the cap holds
                val used = StreamBuffer.usedBytes()
                val cap = StreamBuffer.capBytes.toLong()
                val why = when {
                    exo.playbackState != Player.STATE_READY -> "not ready"
                    c.scrubbing -> "the timeline is being moved"
                    ahead < target / 2 && !toEnd && (cap <= 0 || used < cap / 2) -> "buffer low, $ahead ms"
                    else -> null
                }
                // what the stats line says about the pictures, in the log each time its wording changes (not each picture)
                val row = c.scrubbingRows().let { "${it.first} | ${it.second}" }
                // while making waits, a changed count is logged too (none should be made then)
                val kind = if (row.endsWith("waiting for buffer")) row else row.replace(digits, "#")
                if (kind != rowKind) { rowKind = kind; Timber.tag(com.notdxbi.dxbi.tv.marquee.SourceReads.TAG).i("scrubbing rows: $row") }
                // the maker's wait is never silent: how far the buffer is when it starts waiting, then every 15 s
                if (!r.clear && exo.playbackState == Player.STATE_READY && !c.scrubbing && waitTicks++ % 60 == 0)
                    Timber.tag(com.notdxbi.dxbi.tv.marquee.SourceReads.TAG).i("waiting: buffer $ahead ms of $target, memory $used of $cap bytes")
                val paused = !exo.playWhenReady && exo.playbackState == Player.STATE_READY && !c.scrubbing
                if (paused) { full = 0; if (!r.clear) { r.free("paused"); byPause = true } }
                else if (why != null) { full = 0; byPause = false; r.hold(why) }
                else if (byPause && r.clear && !toEnd && ahead < target - 1000) { full = 0; byPause = false; r.hold("playing again, buffer $ahead ms of $target") }
                else if (!r.clear) {
                    val capFull = cap > 0 && used >= cap / 10 * 9
                    // full = the player has stopped loading (its buffer is at its limit), not just near it
                    full = if (!exo.isLoading && (ahead >= target - 1000 || toEnd || capFull)) full + 1 else 0
                    if (full >= 2) r.free(if (toEnd) "buffered to the end" else if (ahead >= target - 1000) "buffer $ahead ms of $target" else "buffer $ahead ms, memory cap full")
                }
                handler.postDelayed(this, 250)
            }
        }
        handler.post(tick)
    }

    /** Closes the player and says how it went ([positionMs]/[durationMs]: where another app left it, instead of this one) */
    private fun finishWith(ended: Boolean = false, error: String? = null, next: Boolean = false, positionMs: Long? = null, durationMs: Long? = null, auto: Boolean = false, dead: Boolean = false, switch: Boolean = false) {
        if (closed) return
        closed = true
        val exitAt = android.os.SystemClock.uptimeMillis()
        if (LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit start at $exitAt")
        val exo = player
        val duration = durationMs?.takeIf { it > 0 } ?: exo?.duration?.takeIf { it != C.TIME_UNSET } ?: 0L
        val position = if (ended) duration else positionMs ?: exo?.currentPosition ?: 0L
        // Leaving: the picture and sound stop first, before anything is kept (Bikram, 2026-12-03: exiting was glitchy).
        // stop() lets the codecs go on the player's own thread, so release() in onDestroy no longer waits on them.
        // Another video follows (Next, a source picked in the panel, a dead source's next one): the player is
        // released outright, so the next one gets the TV's one 4K decoder (as yieldDecoder does for Live TV). The
        // release is posted (this can run inside the player's own listener) ahead of the next play, which Play
        // starts from a coroutine posted after it.
        if (exo != null) {
            exo.stop()
            if (next || switch || dead) { player = null; android.os.Handler(mainLooper).post { exo.release() } }
        }
        if (LogFile.debugLogging) Timber.tag("MarqueeExit").d("player stopped at ${android.os.SystemClock.uptimeMillis()}")
        maker?.stop()
        images?.stop()
        reads?.close()
        easy?.close()
        handler.removeCallbacksAndMessages(null)
        if (::controls.isInitialized) controls.release()
        if (live == null && extras?.keep(position, duration, ended) != true) PlaybackBus.closed(position, duration, ended, error, next, auto, dead, switch)
        val finishAt = android.os.SystemClock.uptimeMillis()
        finish()
        if (LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit work ${finishAt - exitAt} ms, then finish() ${android.os.SystemClock.uptimeMillis() - finishAt} ms")
    }

    override fun onPause() {
        val t = android.os.SystemClock.uptimeMillis()
        super.onPause()
        try { paused() } finally { if (closed && LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit pause ${android.os.SystemClock.uptimeMillis() - t} ms") }
    }
    private fun paused() {
        // Leaving the app (Home button) pauses, unless it carries on in the phone app's small window;
        // the progress so far is kept
        // Live TV too: anything opened over it stops it (Bikram, 2026-12-03); only Live's own panels, drawn in this page, keep it playing
        // (the Sources panel over the video is not leaving: the video plays on behind it)
        if (!overlayUp && (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !isInPictureInPictureMode)) player?.pause()
        // closed: the close already kept the spot; a second report here sent it all again (and a Trakt pause after the stop)
        if (!closed) report()
    }

    /**
     * Live TV: covered completely (an opaque page, a film, the Home button) it pauses, and only then,
     * coming back, does it start again at live (Bikram, 2026-11-26: not back to the paused spot).
     * Behind a see-through page it keeps playing, and coming back touches nothing: no seek, no
     * prepare, so the buffer it built stays (Bikram, 2026-11-27: never rebuffer a stream that works)
     */
    private var liveLeft = false
    override fun onStop() {
        val t = android.os.SystemClock.uptimeMillis()
        super.onStop()
        try { stopped() } finally { if (closed && LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit stop ${android.os.SystemClock.uptimeMillis() - t} ms") }
    }
    private fun stopped() {
        // covered: the checks and the link stats stop with the picture, and start again on return
        if (live != null) { player?.pause(); liveLeft = true; live?.hold(true); handler.removeCallbacks(cushionTick) }
        // Home or TV off is leaving, not an interruption: Marquee won't reopen this video by itself
        if (!isChangingConfigurations && !closed) PlaybackBus.left()
    }
    override fun onResume() {
        super.onResume()
        // back from the Sources panel: a pick plays from this spot; with none, a source found dead meanwhile carries on
        if (overlayUp) {
            overlayUp = false
            val pick = com.notdxbi.dxbi.tv.marquee.Play.switchTo
            if (pick != null) { note("pick from the panel, playing it from ${player?.currentPosition} ms"); finishWith(switch = true) }
            else if (deadHeld) finishWith(error = lastError, dead = !deadFinal)
        }
        if (liveReleased) { recreate(); return }
        val exo = player ?: return
        if (live == null) return
        if (liveLeft) {
            liveLeft = false
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live resumed at live")
            live?.hold(false); handler.postDelayed(cushionTick, 1_000)
            if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
            exo.seekToDefaultPosition()
            exo.play()
        } else if (!exo.playWhenReady) { exo.seekToDefaultPosition(); exo.play() }
    }

    /**
     * Live TV behind a film that is starting: release the player outright. stop() let the codec go on the
     * player's own thread, after the film had already asked for the TV's one 4K decoder, so the film
     * sometimes got a software decoder and closed (Bikram, 2026-11-27). release() returns only once the
     * codecs are freed. Coming back, the page is rebuilt and tunes the channel again, at live.
     */
    private var liveReleased = false
    /** The auto-hide whose grace a Back already used: one Back is forgiven, the next one leaves */
    private var graceUsed = 0L
    private fun yieldDecoder() {
        if (live == null || liveReleased) return
        liveReleased = true
        live?.release()
        liveSources?.release()
        playerView.player = null
        player?.release()
        player = null
    }

    /**
     * Leaving Live TV for another page: picture and sound stop at once (stop() lets the codecs go on the player's own
     * thread), and the player is released after the page has drawn, so the main thread is never held up.
     */
    private fun unloadLive() {
        if (live == null || liveReleased) return
        liveReleased = true
        live?.release()
        liveSources?.release()
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live unload at ${android.os.SystemClock.uptimeMillis()}")
        val exo = player ?: return
        player = null
        exo.stop()
        playerView.visibility = View.INVISIBLE
        handler.removeCallbacksAndMessages(null)
        if (::controls.isInitialized) controls.release()
        android.os.Handler(mainLooper).post {
            exo.release()
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live player released at ${android.os.SystemClock.uptimeMillis()}")
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        extras?.leaving()
    }

    /** The phone app's small window (dx.bi TV never opens one): just the picture in it, a little bigger subtitles */
    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (inPip) {
            if (::controls.isInitialized) controls.hide()
            skipButton.visibility = View.GONE
            seekFlash.visibility = View.GONE
            if (::upNextCard.isInitialized) upNextCard.visibility = View.GONE
            playerView.subtitleView?.setFractionalTextSize(subtitleSize * 1.6f)
        } else {
            playerView.subtitleView?.setFractionalTextSize(subtitleSize)
            // The small window was closed (not opened back up): the video's over
            if (lifecycle.currentState == Lifecycle.State.CREATED) finishWith()
        }
    }

    /** What the phone app's part of the player can ask of it */
    private val host = object : PlayerHost {
        override val activity get() = this@PlayerActivity
        override val playerView get() = this@PlayerActivity.playerView
        override val seekFlash get() = this@PlayerActivity.seekFlash
        override fun seek(direction: Int) = this@PlayerActivity.seek(direction)
        override fun shiftSubtitles(byMs: Long) = this@PlayerActivity.shiftSubtitles(byMs)
        override fun leaveParty() { PlaybackBus.listener?.onPartyLeave() }
        override fun finishWith(ended: Boolean, next: Boolean, positionMs: Long?, durationMs: Long?) =
            this@PlayerActivity.finishWith(ended = ended, next = next, positionMs = positionMs, durationMs = durationMs)

        override fun flash(text: String, forMs: Long) {
            handler.removeCallbacks(hideFlash)
            if (text.isEmpty()) {
                seekFlash.visibility = View.GONE
                return
            }
            seekFlash.text = text
            seekFlash.visibility = View.VISIBLE
            handler.postDelayed(hideFlash, forMs)
        }
    }

    /** Settings → Match frame rate: the TV's mode with the film's rate (24p for films), same resolution, where it has one */
    private var frameRateMatched = false
    private fun matchFrameRate(fps: Float) {
        if (frameRateMatched || fps <= 0f || !com.notdxbi.dxbi.tv.marquee.Prefs.matchFrameRate || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        frameRateMatched = true
        @Suppress("DEPRECATION") val display = windowManager.defaultDisplay
        val now = display.mode
        val same = display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        val pick = same.firstOrNull { kotlin.math.abs(it.refreshRate - fps) < 0.05f }
            ?: same.firstOrNull { kotlin.math.abs(it.refreshRate - fps * 2) < 0.1f } ?: return
        Timber.tag("MarqueeFrameRate").i("video ${fps} fps: mode ${now.refreshRate} Hz -> ${pick.refreshRate} Hz")
        if (pick.modeId != now.modeId) window.attributes = window.attributes.apply { preferredDisplayModeId = pick.modeId }
    }

    /**
     * Media3 draws subtitles inside the picture's frame, so zooming in (or Fill, or removing black
     * bars) scaled them with the picture and pushed them off the screen. They're drawn over the
     * player instead, over the part of the picture that's on screen: under the video as before,
     * and never past the screen's edges whatever the zoom. Re-measured only when the frame moves.
     */
    private fun subtitlesOnScreen() {
        val subs = playerView.subtitleView ?: return
        val overlay = playerView.overlayFrameLayout ?: return
        val frame = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        // white words with a soft shadow, no black box (the TV's caption settings default to a box);
        // Stremio's own subtitle colours, when sent, replace this
        // Settings → Subtitles: size, and a soft shadow or a dark box behind the words
        if (!styled) subtitleSize = com.notdxbi.dxbi.tv.marquee.Prefs.subtitleSize
        val box = com.notdxbi.dxbi.tv.marquee.Prefs.subtitleBox
        if (!styled) subStyle(CaptionStyleCompat(Color.WHITE, if (box) 0xB3000000.toInt() else Color.TRANSPARENT, Color.TRANSPARENT,
            if (box) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, 0xE6000000.toInt(), Typeface.create("sans-serif-medium", Typeface.NORMAL)))
        if (!styled) { subs.setFractionalTextSize(subtitleSize); subs.setBottomPaddingFraction(0.03f) }
        subs.setApplyEmbeddedFontSizes(false)
        if (subs.parent !== overlay) {
            (subs.parent as? android.view.ViewGroup)?.removeView(subs)
            overlay.addView(subs, android.widget.FrameLayout.LayoutParams(0, 0))
        }
        var last = android.graphics.Rect()
        playerView.viewTreeObserver.addOnPreDrawListener {
            // the frame as drawn (scaled about its centre, then moved), within the player
            val cx = frame.left + frame.width / 2f + frame.translationX
            val cy = frame.top + frame.height / 2f + frame.translationY
            val hw = frame.width * frame.scaleX / 2f
            val hh = frame.height * frame.scaleY / 2f
            val shown = android.graphics.Rect(
                maxOf(0, (cx - hw).toInt()), maxOf(0, (cy - hh).toInt()),
                minOf(playerView.width, (cx + hw).toInt()), minOf(playerView.height, (cy + hh).toInt()),
            )
            if (shown.width() <= 0 || shown.height() <= 0 || shown == last) return@addOnPreDrawListener true
            last = shown
            // across the picture's width, down to the bottom of the screen (into a film's black bar,
            // as Netflix does), so lines sit low and the same size whatever the picture's shape
            subs.layoutParams = (subs.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
                width = shown.width()
                height = playerView.height
                leftMargin = shown.left
                topMargin = 0
            }
            false // drawn on the next frame, at the new size
        }
    }

    override fun onDestroy() {
        if (!closed) finishWith()
        handler.removeCallbacksAndMessages(null)
        if (PlaybackBus.player === this) PlaybackBus.player = null
        if (liveOne?.get() === this) liveOne = null
        if (::controls.isInitialized) controls.release()
        if (::zoom.isInitialized) zoom.release()
        extras?.release()
        live?.release()
        liveSources?.release()
        overlay?.release()
        overlay = null
        player?.release()
        player = null
        super.onDestroy()
    }

    /**
     * Stremio's subtitle settings (size, colours, outline, position) instead of the player's white
     * text on black boxes. Colours come as #RRGGBB or #RRGGBBAA.
     */
    private var styled = false

    /** The subtitle style before any dimming, and whether the playing video is HDR10, HLG or Dolby Vision */
    private var subBase: CaptionStyleCompat? = null
    var hdrVideo = false
        private set

    /** The film or episode playing, for the subtitle dimming picked in the player for it */
    private var titleKey = ""

    /** Whether subtitles are dimmed on HDR and Dolby Vision for this title: its own pick, else Settings */
    fun subDimOn() = SubDimMemory.get(this, titleKey) ?: com.notdxbi.dxbi.tv.marquee.Prefs.subtitleHdrDim

    /** The player's Subtitles → Appearance → Enable dimming: kept for this film or episode only */
    fun setSubDim(on: Boolean) {
        SubDimMemory.save(this, titleKey, on)
        subBase?.let { subStyle(it) }
    }

    /**
     * Sets the subtitle style, dimmed on HDR and Dolby Vision video when Settings → Subtitles → Dim on HDR
     * and Dolby Vision is on: every colour scaled to 58%, Nuvio's level at its default (white becomes #949494).
     */
    private fun subStyle(base: CaptionStyleCompat) {
        subBase = base
        val view = playerView.subtitleView ?: return
        val factor = if (hdrVideo && subDimOn()) HDR_SUB_DIM else 1f
        fun dim(c: Int) = if (factor == 1f) c else Color.argb(Color.alpha(c), (Color.red(c) * factor).toInt(), (Color.green(c) * factor).toInt(), (Color.blue(c) * factor).toInt())
        view.setStyle(CaptionStyleCompat(dim(base.foregroundColor), dim(base.backgroundColor), dim(base.windowColor), base.edgeType, dim(base.edgeColor), base.typeface))
        if (LogFile.debugLogging) Timber.tag("MarqueeSubs").d("dim factor=$factor hdr=$hdrVideo text=#%08X".format(dim(base.foregroundColor)))
    }

    private fun styleSubtitles(style: JSONObject) {
        val view = playerView.subtitleView ?: return
        styled = true
        fun color(key: String, fallback: Int): Int {
            val hex = style.optString(key).removePrefix("#")
            val v = hex.toLongOrNull(16) ?: return fallback
            return when (hex.length) {
                6 -> (0xFF000000 or v).toInt()
                8 -> ((v and 0xFF) shl 24 or (v ushr 8)).toInt()
                else -> fallback
            }
        }
        val opacity = (style.optDouble("opacity", 100.0) / 100).coerceIn(0.0, 1.0)
        val text = color("text", Color.WHITE).let { Color.argb((Color.alpha(it) * opacity).toInt(), Color.red(it), Color.green(it), Color.blue(it)) }
        val outline = color("outline", Color.BLACK)
        val typeface = if (style.optBoolean("bold")) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        subStyle(CaptionStyleCompat(
            text,
            color("background", Color.TRANSPARENT),
            Color.TRANSPARENT,
            if (Color.alpha(outline) > 0) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
            outline,
            typeface,
        ))
        // the file's own colours and sizes would win over these otherwise
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        val size = style.optDouble("size", 100.0).coerceIn(50.0, 300.0) / 100
        subtitleSize = (SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * size).toFloat()
        view.setFractionalTextSize(subtitleSize)
        // Stremio's offset is how far up from the bottom of the picture the lines sit
        val offset = style.optDouble("offset", 5.0).coerceIn(0.0, 40.0) / 100
        view.setBottomPaddingFraction(0f)
        view.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val pad = ((bottom - top) * offset).toInt()
            if (v.paddingBottom != pad) v.post { v.setPadding(0, 0, 0, pad) }
        }
    }

    private fun subtitleMime(url: String): String {
        val path = Uri.parse(url).lastPathSegment?.lowercase() ?: ""
        return when {
            path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            path.endsWith(".ttml") || path.endsWith(".dfxp") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    /** Errors about the file itself (its format or codecs), not the connection: another player may manage */
    private fun cantHandle(error: PlaybackException): Boolean = error.errorCode in setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    )

    private fun describe(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "the server refused it"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "the connection failed"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
            // No software decoders are bundled: DTS and TrueHD audio (common in BluRay rips) only play
            // on TVs that decode them
            "this ${if (extras != null) "phone" else "TV"} can't decode its video or audio format (DTS and TrueHD audio often can't play: pick a release with AAC, AC3 or DD+ audio)"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "its file format isn't supported"
        else -> error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
    }

    /** The total runtime under the name at the top: on its own for a film, after the episode for a show ("S4 E11 · The Contest · 23m") */
    private fun showRuntime(duration: Long) {
        if (duration == C.TIME_UNSET || duration <= 0) return
        val line = findViewById<TextView>(R.id.top_title_episode) ?: return
        val episode = currentStream?.optString("episode").orEmpty()
        val min = ((duration + 30_000L) / 60_000L).coerceAtLeast(1L)
        val runtime = if (min >= 60) (if (min % 60 == 0L) "${min / 60}h" else "${min / 60}h ${min % 60}m") else "${min}m"
        line.text = if (episode.isEmpty()) runtime else "$episode · $runtime"
        line.visibility = View.VISIBLE
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        const val EXTRA_STREAM = "stream"
        /** Subtitle colours on HDR and Dolby Vision video when dimmed: Nuvio's default level (0.7 x 40 + 30 = 58%) */
        private const val HDR_SUB_DIM = 0.58f
        /** No first picture within this long of the start: the source is dead (debug builds can shorten it: Play, "testDeadAfterMs") */
        const val DEAD_AFTER_MS = 20_000L
        /** The Live TV player, if one is open: a film starting asks it to give up the decoders */
        private var liveOne: java.lang.ref.WeakReference<PlayerActivity>? = null
        /** True while a Live TV player is open: going to Live TV brings that one back instead of tuning again */
        val liveOpen get() = liveOne?.get()?.let { !it.isFinishing && !it.isDestroyed } == true
        private const val PROGRESS_INTERVAL_MS = 5000L
        private const val SEEK_STEP_MS = 10_000L
        /** The film's final index is not in yet: the seek bar and the stats say so, and no scrub pictures are made */
        private const val WAITING_INDEX = "waiting on end index"
        /** How long after the controls hide a Back still only counts as "hide the controls" */
        private const val BACK_GRACE_MS = 3_000L
    }
}

/**
 * How much of the stream the player keeps ahead. Media3's stock buffer aims for 50 s but stops at
 * 144,310,272 bytes, which holds only about 11 s of a 100 Mbps remux, so a burst in the bitrate drains it.
 * Here the byte limit grows with the memory Android gives the app (largeHeap): up to 256 MB, leaving
 * 128 MB of the heap for everything else. Low-bitrate streams still stop at 60 s, so they use no more.
 * After a stall it waits for 10 s instead of 5 s, so one longer pause replaces a run of short ones.
 */
@androidx.media3.common.util.UnstableApi
object StreamBuffer {
    /** Seconds ahead it fills up to: Settings → Load ahead */
    @Volatile var maxMs = 30_000
        private set
    @Volatile var control: androidx.media3.exoplayer.DefaultLoadControl? = null
    var capBytes = 0
        private set

    fun make(context: android.content.Context, live: Boolean = false): androidx.media3.exoplayer.DefaultLoadControl {
        com.notdxbi.dxbi.tv.marquee.Prefs.init(context)
        val prefs = com.notdxbi.dxbi.tv.marquee.Prefs
        maxMs = prefs.loadAheadS * 1000
        // Settings → Memory cap, never more than the heap Android gives the app leaves room for
        val heap = Runtime.getRuntime().maxMemory()
        val room = (heap - 128L * 1024 * 1024).coerceAtLeast(androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MUXED_BUFFER_SIZE.toLong())
        capBytes = minOf(prefs.memoryCapMb * 1024L * 1024, room).toInt()
        val startMs = prefs.startAfterS * 1000
        // live: after a stall, 10 s ready at least, and the cushion's aim when more (LiveCushion.Load), so one stall
        // doesn't become five
        if (live) return LiveCushion.Load(maxMs, maxMs, startMs, minOf(LiveCushion.REBUILD_MS, maxMs), capBytes).also { control = it }
        // a film's own sizes; the cushion's resume rule only acts if the stream turns out to be live (LiveCushion.isLive)
        return LiveCushion.Load(maxMs, maxMs, startMs, maxOf(startMs, 5_000), capBytes).also { control = it }
    }

    /** Bytes held in the buffer now */
    fun usedBytes(): Long = control?.allocator?.totalBytesAllocated?.toLong() ?: 0L
}

/** Thrown when a link opens to Real-cachesvc's "this file is gone" clip: the source is dead, and trying again will not change it */
class DeadSourceException(message: String) : java.io.IOException(message)

/** Real-cachesvc (through swarmio) answers a dead file with a redirect to a short clip such as /videos/failed_infringement_v2.mp4 */
private val FAILED_CLIP = Regex("""/videos/[a-z_]+_v\d+\.mp4$""")

/**
 * Why a load error means the source is dead, or null when it may still come right (a timeout, a dropped connection:
 * those keep their retries). Dead: the failed-file clip, any 404 or 410, any 503 from streammount (it answers so only after
 * its own tries of every release failed, in 7 to 11 s), and from another host a 5xx whose body says a release isn't playable.
 */
@OptIn(UnstableApi::class)
internal fun deadReason(error: Throwable?): String? {
    var t = error
    while (t != null) {
        if (t is DeadSourceException) return t.message
        if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            val code = t.responseCode
            if (code == 404 || code == 410) return "HTTP $code"
            // streammount answers 503 only once its own tries of every release failed: that is final, whatever it says
            val host = t.dataSpec.uri.host.orEmpty()
            if (code == 503 && host.startsWith("streammount.")) return "HTTP 503 from streammount"
            // the wording, as a backup for another host: "tried 3 release(s), none playable", "No playable release found",
            // "No playable Stremio release found", "release previously failed"
            if (code in 500..599) {
                val body = String(t.responseBody, Charsets.UTF_8)
                if (body.contains("playable", ignoreCase = true) || body.contains("release previously failed", ignoreCase = true)) return "HTTP $code, no playable release"
            }
        }
        t = t.cause
    }
    return null
}

@OptIn(UnstableApi::class)
/**
 * Media3's DASH parser reads a ContentProtection schemeIdUri "urn:uuid:<id>" and a cenc:default_KID with UUID.fromString,
 * which refuses an id written without dashes (Hulu writes its key ids so), and the whole manifest fails. Only the manifest itself ([manifest]) is read whole and mended.
 */
private class DashUuidFix(
    private val up: androidx.media3.datasource.DataSource,
    private val manifest: Uri,
) : androidx.media3.datasource.DataSource by up {
    private var body: ByteArray? = null
    private var at = 0
    private var uri: Uri? = null
    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        if (manifest == Uri.EMPTY || dataSpec.uri != manifest) { body = null; return up.open(dataSpec) }
        up.open(dataSpec)
        uri = up.uri
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        try {
            while (true) { val n = up.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
        } finally { up.close() }
        val text = out.toString("UTF-8").replace(UUID_NO_DASHES) { m -> m.groupValues[1] + m.groupValues.subList(2, 7).joinToString("-") + m.groupValues[7] }
        body = text.toByteArray(Charsets.UTF_8); at = 0
        return body!!.size.toLong()
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val b = body ?: return up.read(buffer, offset, length)
        if (at >= b.size) return C.RESULT_END_OF_INPUT
        val n = minOf(length, b.size - at)
        System.arraycopy(b, at, buffer, offset, n); at += n
        return n
    }
    override fun getUri(): Uri? = if (body != null) uri else up.uri
    override fun close() { if (body != null) { body = null; at = 0 } else up.close() }
    private companion object {
        /** A scheme "urn:uuid:<32 hex>" or a key id cenc:default_KID="<32 hex>" (Hulu's), each read by UUID.fromString */
        val UUID_NO_DASHES = Regex("""(urn:uuid:|default_KID=")([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})(?![0-9a-fA-F-])(")?""", RegexOption.IGNORE_CASE)
    }
}

/** Opens like the data source it wraps, then turns Real-cachesvc's failed-file clip (the address it ended up at) into a [DeadSourceException] */
@OptIn(UnstableApi::class)
private class DeadWatch(
    private val up: androidx.media3.datasource.DataSource,
    /** The film's own address: only its file is judged by size (subtitles are small) */
    private val main: Uri,
    /** No first picture yet */
    private val early: () -> Boolean,
) : androidx.media3.datasource.DataSource by up {
    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        val length = up.open(dataSpec)
        val final = up.uri
        if (final != null && FAILED_CLIP.containsMatchIn(final.path.orEmpty())) {
            val host = final.host
            up.close()
            throw DeadSourceException("Real-cachesvc's failed-file clip (from $host)")
        }
        // the same clip served at an ordinary address is a file under 1 MB (a playlist or manifest is small by nature: not judged)
        if (dataSpec.uri == main && early()) {
            val h = up.responseHeaders
            fun header(name: String) = h.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull().orEmpty()
            val type = header("Content-Type").lowercase()
            val total = header("Content-Range").substringAfterLast('/', "").toLongOrNull()
                ?: if (dataSpec.position == 0L) length.takeIf { it != C.LENGTH_UNSET.toLong() && dataSpec.length == C.LENGTH_UNSET.toLong() } else null
            val manifest = listOf("mpegurl", "dash", "xml", "json", "text", "html").any { type.contains(it) }
            if (total != null && total > 0 && total < 1_000_000 && !manifest) {
                val host = final?.host
                up.close()
                throw DeadSourceException("a ${total / 1000} KB file, too small for a film (from $host)")
            }
        }
        return length
    }
    override fun getResponseHeaders(): Map<String, List<String>> = up.responseHeaders
}
