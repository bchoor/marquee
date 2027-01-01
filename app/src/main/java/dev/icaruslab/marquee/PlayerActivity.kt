package dev.icaruslab.marquee

import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import dev.icaruslab.marquee.marquee.LogFile
import dev.icaruslab.marquee.player.Decoders
import dev.icaruslab.marquee.player.EndCards
import dev.icaruslab.marquee.player.SubtitleLook
import dev.icaruslab.marquee.player.troubleWords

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

    /** "drm": {"type": "widevine", "licenseUrl", "licenseHeaders": {}} from an extension stream, or null */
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
            // before the encrypted episode, and switching the decoder to secure at that boundary stalls on some devices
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
                        try { dev.icaruslab.marquee.marquee.Api.read(q.optString("url"), 20_000) { j -> j.optJSONArray("subtitles")
                            ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Triple(q.optString("name"), byName, it) } } ?: emptyList() } }
                        catch (err: Exception) { LogFile.failed("PlayerActivity.searchSubtitles", err); emptyList() } // why: no answer leaves this part out; the screen shows what it has
                    }
                }.awaitAll().flatten()
            }
            val byUrl = LinkedHashMap<String, FoundSub>()
            // only the preferred language (Settings → Subtitle language)
            val want = currentStream?.optString("subtitleWant").orEmpty()
            for ((name, byName, sub) in found) {
                val u = sub.optString("url").takeIf { it.isNotEmpty() } ?: continue
                if (want.isNotEmpty() && !dev.icaruslab.marquee.marquee.Play.sameLanguage(sub.optString("lang"), want)) continue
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
                val parsed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SubOverlay.load(source, sub.url, SubtitleLook.mimeOf(sub.url)) }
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
                .setMimeType(SubtitleLook.mimeOf(sub.url))
                .setLanguage(sub.lang.ifEmpty { null })
                .setLabel("${dev.icaruslab.marquee.marquee.Play.language(sub.lang)} · ${sub.addon}")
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
        fun lang3(l: String?) = try { java.util.Locale.forLanguageTag(l ?: "").isO3Language } catch (err: Exception) { LogFile.failed("PlayerActivity.lang3", err); l.orEmpty() } // why: an unreadable value reads as the default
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

    private lateinit var controls: Controls
    private lateinit var zoom: dev.icaruslab.marquee.player.Framing
    private lateinit var playerView: PlayerView
    /** Subtitle size (Settings) as a share of the screen's height; a little under Media3's 5.33%, as TV players use */
    private var subtitleSize = 0.045f

    private val sound = dev.icaruslab.marquee.player.VoiceLift()
    private lateinit var cards: EndCards
    @Volatile private var subtitleDelayMs = 0L
    /** Settings > Audio > Offset: the sound shifted by this many ms (positive = later) */
    @Volatile private var audioDelayMs = 0L
    // Settings → Screensaver: the picture dims after this long paused
    private var dim: View? = null
    private val screensaver = Runnable { dim?.animate()?.alpha(1f)?.setDuration(800)?.start() }
    private var statsOpened = false

    private lateinit var notice: TextView
    private lateinit var timeOfDay: TextView
    private var showClock = true
    private lateinit var loading: View
    private lateinit var loadingWords: TextView
    @Volatile private var busyUntil = 0L
    // What arrives from the source while the picture waits: whether the server has sent anything
    // yet (a cold file can take a while to start), and how fast
    private val bytesIn = java.util.concurrent.atomic.AtomicLong()
    private var lastBytes = 0L
    private var lastBytesAt = 0L
    private var rate = 0.0 // bytes a second, smoothed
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
        if (got == 0L) return "The server is preparing the file…"
        val need = if (everReady) 5.0 else 2.5 // seconds the player wants before it plays (Media3's defaults)
        val ready = (exo.totalBufferedDuration / 1000.0).coerceAtMost(need)
        return "Receiving %.1f MB/s · %.1f of %.1f s ready".format(rate / 1_000_000, ready, need)
    }
    private val ticks = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    /** finishWith ran: the result is sent, nothing more is reported */
    private var closed = false
    /** The film's length once the player knows it, for [maker] (read off the main thread) */
    @Volatile private var lengthNow = 0L
    /** A film played from a link: the one reader every read of it goes through, and the scrub pictures made on this TV */
    private var reads: dev.icaruslab.marquee.marquee.SourceReads? = null
    private var maker: dev.icaruslab.marquee.marquee.ScrubMaker? = null
    /** Starts a new maker for this film; and whether a decode error has had its one retry */
    private var remake: (() -> Unit)? = null
    private var decodeRetried = false // why: one retry per screen, a single yes or no, not a step in a flow
    /** A film on Fast start: played from the front at once, its index read on its own (FastIndex); null when it is off, for live TV and for a peer stream */
    private var easy: FastIndex? = null
    /** A Fast start resume before the first picture: where it goes (ms), -1 when none (R7) */
    private var resumeTo = -1L
    /** A Fast start seek waiting for its spot: where it goes and where it was asked from (ms), -1 when none */
    private var goingTo = -1L
    private var goingFrom = 0L
    private var goingSince = 0L
    /** The player was sent to [goingTo] at once (the index is in); it comes back to [goingFrom] if the spot is not there in a frame */
    private var goingSent = false
    /** The jump's early read stepped aside while the player waited for data; it goes again when the film plays */
    private var stepped = false
    /** The player last landed by a byte guess (no index yet): once the index is in it goes again to where it is, exactly */
    private var guessed = false
    /** The next seek is our own jump, not the viewer moving the timeline */
    private var jumping = false
    private var easyFirstPicture = false
    /** Debug builds: the next frame shown is a seek's first, logged with its own time (where the seek really landed) */
    @Volatile private var easyLanding = false
    /** A stream that says how to get its scrub pictures ([dev.icaruslab.marquee.marquee.ScrubImages]), and whether playback has room for them now */
    private var images: dev.icaruslab.marquee.marquee.ScrubImages? = null
    @Volatile private var roomNow = false
    @Volatile private var positionNow = 0L
    private var lastError: String? = null
    // why: the only record that the next resume must prepare again: the player's own state is idle after any error
    private var decoderTaken = false
    private var subsPicked = false
    private var currentStream: JSONObject? = null
    /** Which source is playing (the page's sourceKey), for the audio track picked last time */
    var sourceKey = ""
        private set
    private var audioRestored = false

    /** Live TV (Marquee): its channel list, banner and keys over this player; null for films and episodes */
    private var live: dev.icaruslab.marquee.marquee.LiveOverlay? = null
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
        ticks.removeCallbacks(cushionTick)
        ticks.postDelayed(cushionTick, 1_000)
        // a live event with other sources: they are checked quietly, and a clearly better one offered (as Live TV's copies)
        if (live == null && liveSources == null) dev.icaruslab.marquee.marquee.Play.liveChoices()?.let { (list, at) ->
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live event with ${list.size} sources, playing source ${at + 1}")
            liveSources = dev.icaruslab.marquee.marquee.LiveSources(this, findViewById(android.R.id.content), object : dev.icaruslab.marquee.marquee.LiveSources.Host {
                override fun smoothMs() = LiveCushion.smoothMs()
                override fun now() = liveNow()
                override fun urls() = list.map { it.url }
                override fun heights() = list.map { it.res }
                override fun current() = at
                override fun switchTo(i: Int) {
                    dev.icaruslab.marquee.marquee.Play.switchTo = list[i]
                    // a live event starts the new source at its live edge, not at this one's spot
                    finishWith(switch = true, positionMs = 0L)
                }
            }).also { it.newSource(); it.start() }
        }
    }

    /** OK went down on the offer: its release is eaten too */
    private var offerOkDown = false

    /** A live event's source checks (not Live TV's, which LiveOverlay holds) */
    private var liveSources: dev.icaruslab.marquee.marquee.LiveSources? = null

    /** The playing source as the player has it: picture height, sound language, delivery */
    private fun liveNow(): dev.icaruslab.marquee.marquee.LiveOverlay.Now {
        val exo = player
        val audio = exo?.currentTracks?.groups?.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
        val lang = audio?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).language } }
        return dev.icaruslab.marquee.marquee.LiveOverlay.Now(exo?.videoFormat?.height?.takeIf { it > 0 }, lang ?: exo?.audioFormat?.language,
            (controls as? PlayerControls)?.liveDelivery())
    }

    private val cushionTick = object : Runnable {
        override fun run() {
            player?.let { LiveCushion.tick(it) }
            ticks.postDelayed(this, 1_000)
        }
    }

    /**
     * Live TV subtitles: live captions often run late, so a channel starts without them unless they
     * were turned on for it in the Subtitles menu; then its track in Settings' language, or one with no language tag
     * (many channels' copies carry none). Set before each tune, so a channel's own track is picked as it loads.
     */
    private fun liveSubtitles(exo: Player) {
        val id = live?.playing?.id ?: return
        // a channel's own pick wins; otherwise the right pane's "Always show subtitles" (off by default)
        val on = dev.icaruslab.marquee.marquee.Store.liveSubsPicked(id) ?: dev.icaruslab.marquee.marquee.Live.alwaysSubtitles
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !on)
            .setPreferredTextLanguage(dev.icaruslab.marquee.marquee.Prefs.subtitleLanguage)
            .setSelectUndeterminedTextLanguage(on)
            .build()
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live subtitles ${if (on) "on" else "off"} for $id")
    }

    /** A subtitle track or Off was picked in the Subtitles menu: on Live TV, remembered for this channel */
    fun subtitlesPicked(shown: Boolean) {
        val id = live?.playing?.id ?: return
        dev.icaruslab.marquee.marquee.Store.setLiveSubs(id, shown)
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live subtitles remembered ${if (shown) "on" else "off"} for $id")
    }

    private fun goLive() { player?.let { it.seekToDefaultPosition(); it.play() }; if (::controls.isInitialized) (controls as? PlayerControls)?.paint() }

    /** Tells the page where playback is, every [PROGRESS_INTERVAL_MS] */
    private val reportProgress: Runnable = Runnable { report(); ticks.postDelayed(reportProgress, PROGRESS_INTERVAL_MS) }
    /** Takes the words in the middle of the screen (a seek's time, a short note) away again */
    private val hideNotice = Runnable { notice.visibility = View.GONE }

    // A stream the TV reads from peers itself: how it's going, while the picture waits for it
    private var peer = false
    /** How many load errors in a row were a 503 (the loader's own count; 0 after any other answer) */
    @Volatile private var in503 = 0
    private var waitingSince = 0L
    private var everReady = false
    private val peerStatus = object : Runnable {
        override fun run() {
            // a dead source holds the screen while the Sources panel is up: nothing is loading
            if (deadHeld) { loading.visibility = View.GONE; ticks.postDelayed(this, 700); return }
            val exo = player
            val waiting = exo == null || exo.playbackState == Player.STATE_BUFFERING || exo.playbackState == Player.STATE_IDLE
            // Any other stream: how long it has been waiting, so slow (a cold start) can be
            // told from stuck (Back tries another source)
            val now = android.os.SystemClock.elapsedRealtime()
            if (!waiting) waitingSince = 0L else if (waitingSince == 0L) waitingSince = now
            val waited = if (waitingSince > 0L) (now - waitingSince) / 1000 else 0L
            // any other stream: a quiet spinner in the middle, a word under it only when it's slow
            val spin = !peer && waiting && (waited >= 1 || !everReady)
            loading.visibility = if (spin) View.VISIBLE else View.GONE
            if (spin && waited >= 2) arrival(now) else { lastBytesAt = 0; rate = 0.0 }  // keeps the rate fresh for the stats
            // just the spinner: no speed or amount downloaded under it
            loadingWords.text = ""
            loadingWords.visibility = if (loadingWords.text.isEmpty()) View.GONE else View.VISIBLE
            // never ready and nothing received in 90 s: it isn't coming, say so instead of spinning on
            if (!peer && !everReady && waited >= 90 && bytesIn.get() == 0L && !closed) {
                finishWith(error = "The source didn't send anything in 90 s. Pick another source.")
                return
            }
            ticks.postDelayed(this, 700)
        }
    }
    /** The time of day at the top, and when the video ends at the speed it plays */
    private val updateClock: Runnable = Runnable {
        player?.let { p ->
            val fmt = android.text.format.DateFormat.getTimeFormat(this)
            val now = System.currentTimeMillis()
            val toGo = if (p.duration <= 0) 0L else ((p.duration - p.currentPosition) / p.playbackParameters.speed).toLong()
            timeOfDay.text = if (toGo <= 0) fmt.format(now) else "${fmt.format(now)} · Ends at ${fmt.format(now + toGo)}"
        }
        ticks.postDelayed(updateClock, 1000)
    }

    /** Edge to edge with the system bars hidden (a swipe shows them for a moment), and the screen kept on */
    private fun fullScreen() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bars = WindowInsetsControllerCompat(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // debug builds: every main-thread message over 16 ms while the player is up and as it closes (tools/screens/tests/player-exit.sh)
        if (BuildConfig.DEBUG) dev.icaruslab.marquee.marquee.MainWatch.watch(600_000)
        fullScreen()
        setContentView(R.layout.player_page)
        notice = findViewById(R.id.seek_flash)
        timeOfDay = findViewById(R.id.clock)
        playerView = findViewById(R.id.player_view)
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
            (notice.parent as android.view.ViewGroup).addView(loading, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        }

        val stream = JSONObject(intent.getStringExtra(EXTRA_STREAM) ?: "{}")
        currentStream = stream
        // debug builds: what Stats for nerds names as From (tools/screens/tests/providers.sh)
        if (LogFile.debugLogging) Timber.tag("MarqueeProvider").d("stats from=${statsFrom(stream)}")
        showClock = stream.optBoolean("clock", true)
        peer = stream.optBoolean("peer", false)
        deadAfterMs = stream.optLong("deadAfterMs", DEAD_AFTER_MS).takeIf { it > 0 } ?: DEAD_AFTER_MS
        // "plain": no words over the picture (title, details, button names): Marquee's player
        val plain = stream.optBoolean("plain", false)
        if (plain) findViewById<View>(R.id.ctl_hint)?.apply { tag = "plain"; visibility = View.GONE }
        // the name at the top, between Back and the clock, and under it the episode and the source's quality
        findViewById<TextView>(R.id.top_title_name)?.text = stream.optString("title")
        findViewById<TextView>(R.id.top_title_episode)?.apply {
            text = stream.optString("subtitle").ifEmpty { stream.optString("episode") }
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        val url = stream.optString("url")
        stream.optJSONObject("subtitleStyle")?.let(::styleSubtitles)
        val isLive = stream.optBoolean("live", false)
        // live from the stream itself: a Live TV channel from the start, anything else once Media3 sees no end (streamLive)
        streamLive = isLive
        if (!isLive) LiveCushion.reset()
        sourceKey = stream.optString("sourceKey").ifEmpty { url.substringBefore('?') }
        titleKey = stream.optString("videoId").ifEmpty { stream.optString("infoId") }
        if (url.isEmpty()) return finishWith(error = "no stream address")

        // headers an add-on asks for on its links (Stremio's proxyHeaders); its own User-Agent replaces ours (Media3 would send both)
        val headers = HashMap<String, String>()
        stream.optJSONObject("headers")?.let { h -> for (k in h.keys()) headers[k] = h.optString(k) }
        val ownAgent = headers.keys.any { "User-Agent".equals(it, true) }
        // the link's login, when it has one in the address, goes out as a header (UrlLogin); a peer stream
        // waits longer for its first bytes, which come only after its details and first pieces arrive
        val http = dev.icaruslab.marquee.marquee.UrlLogin.on(OkHttpClient.Builder())
            .addInterceptor(dev.icaruslab.marquee.marquee.MarqueeServer.auth)
            .readTimeout(if (peer) 150L else 30L, TimeUnit.SECONDS)
            .connectTimeout(20, TimeUnit.SECONDS)
            .build()
        // Fast start (per add-on, Settings > Add-ons): a non-live film of an add-on that has it on shows its picture first, the index on its own (FastIndex)
        easy?.close()
        val fastOn = stream.optBoolean("fast", false)
        easy = if (fastOn && !isLive && !peer) FastIndex(http, url, headers.toMutableMap().apply {
            if (!ownAgent) put("User-Agent", "Marquee/${BuildConfigVersion.name(this@PlayerActivity)}") }) else null
        // one line per play (host only): whether this film starts early, for the checks
        Timber.tag(FastIndex.TAG).i("early start ${if (easy != null) "on" else "off"} (${if (fastOn) "add-on setting" else "add-on setting off"}${if (isLive) ", live" else ""}) host ${Uri.parse(url).host}")
        val online = OkHttpDataSource.Factory(http)
            .setUserAgent(if (ownAgent) null else "Marquee/${BuildConfigVersion.name(this)}")
            .setDefaultRequestProperties(headers)
            .setTransferListener(received)
        // A "/resolve/" link is a redirect that its add-on works out on every request, and the player
        // opens a file several times while starting (the header, then the index at the end). Asking
        // each time can run into the add-on's limit (429). So the link is followed once and cached,
        // and the player reads the file's own address from then on.
        val resolved = java.util.concurrent.ConcurrentHashMap<String, Uri>()
        val addonHeaders = headers.toMap()
        val resolver = object : androidx.media3.datasource.ResolvingDataSource.Resolver {
            override fun resolveDataSpec(spec: androidx.media3.datasource.DataSpec): androidx.media3.datasource.DataSpec {
                val key = spec.uri.toString()
                if (!key.contains("/resolve/")) return spec
                resolved[key]?.let { return spec.withUri(it) }
                val asked = okhttp3.Request.Builder().url(key).header("Range", "bytes=0-0")
                for ((k, v) in addonHeaders) asked.header(k, v)
                if (!ownAgent) asked.header("User-Agent", "Marquee/${BuildConfigVersion.name(this@PlayerActivity)}")
                val req = asked.build()
                http.newCall(req).execute().use { r ->
                    if (r.code == 429) throw androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(429, r.message, null, r.headers.toMultimap(), spec, ByteArray(0))
                    val final = Uri.parse(r.request.url.toString())
                    if (r.isSuccessful && final.toString() != key) resolved[key] = final
                    return if (r.isSuccessful) spec.withUri(final) else spec
                }
            }
        }
        val once = androidx.media3.datasource.ResolvingDataSource.Factory(dev.icaruslab.marquee.marquee.YtChunks(online), resolver)
        // a link that opens to a "this file is gone" clip is a dead source: it says so (see DeadWatch)
        val inner = once
        // a stream that names its manifest type (an extension's DASH or HLS) opens with a small manifest: never judged by size
        val mainUri = if (stream.optString("manifestType").isNotEmpty()) Uri.EMPTY else Uri.parse(url)
        // a DASH manifest whose ContentProtection names its scheme by a UUID without dashes (Hulu's) is mended before parsing
        val dashUri = if (stream.optString("manifestType") == "dash") Uri.parse(url) else Uri.EMPTY
        val dataSource = androidx.media3.datasource.DataSource.Factory { DashUuidFix(DeadWatch(inner.createDataSource(), mainUri) { early() }, dashUri) }
        // A film played from a link: this TV makes its scrub pictures itself, reading the film on a second connection that
        // always gives way to playback (SourceReads). Not made: live TV, and our library's films (they have their own
        // pictures); a stream that is not one file cannot be read that way. Each film not made says why in the log.
        val film = Uri.parse(url)
        val path = film.path.orEmpty().lowercase()
        val picsOff = dev.icaruslab.marquee.marquee.ScrubMaker.off
        val noMaker = when {
            picsOff -> "turned off in Settings"
            isLive -> "live TV"
            stream.optJSONObject("scrub") != null -> "the stream says how to get its pictures"
            dev.icaruslab.marquee.marquee.ScrubThumbs.isLibrary(url) -> "a library film, it has its own pictures"
            peer -> "a stream read from peers by this TV, not a link"
            film.scheme != "http" && film.scheme != "https" -> "not an http link"
            stream.optString("manifestType").isNotEmpty() || path.endsWith(".m3u8") || path.endsWith(".mpd") -> "a stream in pieces (HLS or DASH), not one file"
            stream.optString("audioUrl").isNotEmpty() -> "sound and picture in separate files"
            else -> null
        }
        // a stream in pieces: the stats say which kind this TV cannot make pictures for yet
        val inPieces = noMaker?.startsWith("a stream in pieces") == true
        val pieceKind = if (stream.optString("manifestType") == "dash" || path.endsWith(".mpd")) "DASH" else "HLS"
        if (noMaker != null) Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("skipped: $noMaker")
        else {
            // its own calls, so cutting them never touches playback's; one connection kept open between its reads
            // its reads run on threads of the lowest priority, as everything the maker does
            val lowest = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST); r.run() }, "ScrubRead") } // why: OkHttp needs an executor to set its threads' priority; idle threads end on their own and the maker cancels its calls
            val scrubHttp = http.newBuilder().dispatcher(okhttp3.Dispatcher(lowest)).connectionPool(okhttp3.ConnectionPool(1, 30, TimeUnit.SECONDS)).build()
            val scrubOnline = OkHttpDataSource.Factory(scrubHttp)
                .setUserAgent(if (ownAgent) null else "Marquee/${BuildConfigVersion.name(this)}")
                .setDefaultRequestProperties(headers)
            reads = dev.icaruslab.marquee.marquee.SourceReads(dataSource, androidx.media3.datasource.ResolvingDataSource.Factory(scrubOnline, resolver),
                // a hold cancels the read in flight but keeps the connection: a new TLS handshake costs this TV's CPU
                cut = { scrubHttp.dispatcher.cancelAll() },
                // closing the sockets can wait on the network: never on the main thread, so leaving the player doesn't
                shut = { kotlin.concurrent.thread(name = "marquee-scrub-shut") { scrubHttp.dispatcher.cancelAll(); scrubHttp.connectionPool.evictAll(); scrubHttp.dispatcher.executorService.shutdown() } })
        }
        // A host that answers 429 (too many requests: a busy host) is asked again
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
                // a dead source (a 404 or 410, three 503s in a row, the failed-file clip) says so at once: no retries
                in503 = if (code == 503) info.errorCount else 0
                if (deadReason(info.exception, in503) != null) return C.TIME_UNSET
                if (code != null && code in 400..499) return C.TIME_UNSET // a refused link won't start working by waiting
                return super.getRetryDelayMsFor(info)
            }
            override fun getMinimumLoadableRetryCount(dataType: Int) = 5
        }

        // the TV's decoders first, software ones when it has none for a format (Decoders)
        val decoders = Decoders(this, sound, { subtitleDelayMs * 1000 }, { audioDelayMs * 1000 })

        // The TV has one hardware decoder for 4K. A Live TV channel still playing behind Marquee's pages
        // holds it, and a film or episode then fails over to a software decoder that can't play 4K, so the
        // player closes. The channel lets go of it first; it starts again, at live, when you come back to it.
        // (a sports game opened like a channel is not Live TV: the channel behind lets go of the decoder for it too)
        val sportsGame = stream.optString("sportsGame").ifEmpty { null }
        if (isLive && sportsGame == null) liveOne = java.lang.ref.WeakReference(this) else liveOne?.get()?.takeIf { it !== this }?.yieldDecoder()

        val movie = AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).setUsage(C.USAGE_MEDIA).build()
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory().let { f -> dev.icaruslab.marquee.marquee.MkvSegmentEnd.wrap(easy?.extractors(f) ?: dev.icaruslab.marquee.marquee.MkvFrontFirst.wrap(f)) }
        Bitrates.reset()
        // the stats panel's measured bitrates count samples as they're read (Bitrates); every subtitle
        // track stays loaded, so picking one doesn't stop the picture (KeepTextFactory)
        val sources = KeepTextFactory(DefaultMediaSourceFactory(dataSource, Bitrates.factory(extractors)).setLoadErrorHandlingPolicy(errors))
        val exo = ExoPlayer.Builder(this, decoders)
            .setLoadControl(StreamBuffer.make(this, isLive))
            .setMediaSourceFactory(sources)
            .setSeekForwardIncrementMs(SEEK_STEP_MS).setSeekBackIncrementMs(SEEK_STEP_MS)
            .setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(movie, true)
            .build()
        player = exo
        playerView.player = exo
        subSource = dataSource
        overlay?.release()
        overlay = playerView.subtitleView?.let { SubOverlay(exo, it) { subtitleDelayMs + mainStartMs } }
        val accent = try { Color.parseColor(stream.optString("accent")) } catch (err: Exception) { LogFile.failed("PlayerActivity.onCreate", err); dev.icaruslab.marquee.marquee.Ui.ACCENT } // why: an unreadable value reads as the default
        zoom = dev.icaruslab.marquee.player.Framing(playerView)
        subtitlesOnScreen()
        val next = stream.optJSONObject("next")
        dim = View(this).apply { setBackgroundColor(0xE6000000.toInt()); alpha = 0f; isClickable = false; isFocusable = false }
        (window.decorView as android.view.ViewGroup).addView(dim, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        // debug builds: every focus change in the player, for the emulator tests (tools/screens/tests)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, v -> Timber.tag("MarqueeFocus").i("focus " + focusName(v)) }
        controls = PlayerControls(exo, this, playerView, sound, zoom, ::moveSubtitles, ::moveAudio, timeOfDay.takeIf { showClock }, accent, next != null || isLive) { go -> if (isLive && go) goLive() else finishWith(next = go) }
        cards = EndCards(this, stream, { player }, { controls.visible }, { controls.hide() }, ::goTo, { auto -> finishWith(next = true, auto = auto) }, playerView)
        // Sources: for a film or episode only (a trailer or a live channel has none to pick)
        if (isLive || stream.optString("videoId").isEmpty()) findViewById<View>(R.id.ctl_sources)?.visibility = View.GONE
        if (isLive) {
            (controls as? PlayerControls)?.liveBehind = ::behindLive
            // Live TV: the end button reads LIVE
            findViewById<View>(R.id.ctl_next)?.visibility = View.GONE
            findViewById<View>(R.id.ctl_live)?.visibility = View.VISIBLE
            findViewById<View>(R.id.ctl_restart)?.visibility = View.GONE
            (controls as? PlayerControls)?.info = { live?.info() }
        } else {
            val type = stream.optString("infoType"); val id = stream.optString("infoId")
            if (id.isNotEmpty()) (controls as? PlayerControls)?.info = { dev.icaruslab.marquee.marquee.Play.info(type, id, stream.optString("videoId"), stream.optString("infoPoster"), stream.optString("title")) }
        }
        // Jellyfin/Emby films: their own pictures for scrubbing, read once in the background (memory only).
        // Films from a link: made on this TV (ScrubMaker), or the set a Marquee server already holds for the title
        // every seek the timeline makes waits for its spot on a Fast start film (goTo)
        (controls as? PlayerControls)?.seekTo = { goTo(it) }
        // Nerd tools > Connection: the end index's state (Fast start films only)
        (controls as? PlayerControls)?.endIndex = { easy?.let { if (it.ready) "Ready" else if (it.missing) "None in file" else "Waiting" } }
        if (!isLive) (controls as? PlayerControls)?.let { c ->
            val scrubKey = stream.optString("scrubKey")
            val r = reads
            val hint = stream.optJSONObject("scrub")
            if (picsOff) {
                c.makerStatus = "Off in Settings"
                Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("scrubbing rows: ${c.scrubbingLine()}")
            } else if (r != null) {
                val make = { fresh: Boolean -> maker = dev.icaruslab.marquee.marquee.ScrubMaker(r, Uri.parse(url), scrubKey, stream.optString("scrubTitle"), { lengthNow }, { positionNow },
                    { t -> runOnUiThread { if (!closed) c.thumbs = t } }, { why -> runOnUiThread { c.makerProgress = null; c.makerNote = if (why.startsWith("Dolby Vision")) "Not made: $why" else "Failed: $why" } },
                    // debug builds: the emulator tests shorten how often the pictures made so far go to the server
                    stream.optLong("scrubPartMs", 0).takeIf { BuildConfig.DEBUG && it > 0 } ?: dev.icaruslab.marquee.marquee.ScrubMaker.PART_EVERY_MS, fresh)
                    .also { m -> c.makerProgress = { m.shown }; m.firstMs = c.chapters.map { it.startMs }; m.start() } }
                // Settings > Rebuild thumbnails: this film's pictures are dropped and made again
                remake = { make(false) }
                c.rebuildThumbs = { maker?.stop(); c.thumbs = null; c.makerNote = null; make(true) }
                // Fast start: the final index is not available yet: no scrub pictures until it is (they would read the same cold file)
                val e = easy
                if (e != null && !e.ready) {
                    c.makerNote = WAITING_INDEX; c.barNote = WAITING_INDEX
                    FastIndex.log("scrub pictures: $WAITING_INDEX")
                    e.whenIndexed { runOnUiThread { if (!closed && maker == null) { c.makerNote = null; c.barNote = null; FastIndex.log("scrub pictures: started, the index is in"); make(false) } } }
                } else make(false)
                // the first press on the timeline: a seek is coming, playback gets the line now
                c.onScrub = { r.hold("the timeline is being moved") }
                gateReads(exo, r, c)
            } else if (hint != null) {
                // the stream says how to get its pictures (a stream this TV cannot read, marquee-server docs/extensions.md)
                val (m, why) = dev.icaruslab.marquee.marquee.ScrubImages.of(hint, scrubKey, stream.optString("scrubTitle"), { lengthNow }, { positionNow }, { roomNow },
                    { t -> runOnUiThread { if (!closed) c.thumbs = t } }, { why -> runOnUiThread { c.makerProgress = null; c.makerNote = "Failed: $why" } },
                    stream.optLong("scrubPartMs", 0).takeIf { BuildConfig.DEBUG && it > 0 } ?: dev.icaruslab.marquee.marquee.ScrubMaker.PART_EVERY_MS)
                if (m == null) {
                    Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("skipped: $why")
                    c.makerNote = "Not made: $why"
                    Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("scrubbing rows: ${c.scrubbingLine()}")
                } else {
                    images = m
                    c.makerProgress = { m.progress }
                    m.start()
                    gateImages(exo, c)
                }
            } else {
                noMaker?.let { if (inPieces) c.makerStatus = "$pieceKind not supported yet" else c.makerNote = "Not made: $it"; Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("scrubbing rows: ${c.scrubbingLine()}") }
                lifecycleScope.launch { dev.icaruslab.marquee.marquee.ScrubThumbs.load(url)?.let { c.thumbs = it } }
            }
        }
        // the film's own chapters (any source that hands over a file): the timeline gets its gaps and the strip its cards,
        // and their pictures are made before all others
        if (!isLive && url.startsWith("http")) (controls as? PlayerControls)?.let { c ->
            lifecycleScope.launch {
                val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.icaruslab.marquee.marquee.FileChapters.read(url) }
                if (closed || found.isEmpty()) return@launch
                c.chapters = found
                maker?.firstMs = found.map { it.startMs }
                fitControls()
            }
        }
        fitControls()
        PlaybackBus.player = this
        startingTracks(exo, stream)
        if (dev.icaruslab.marquee.marquee.Prefs.nightMode) sound.mode = dev.icaruslab.marquee.player.VoiceLift.MODES.first { it.label == "Night mode" }

        // a DASH stream (an extension's) can have several periods (a clear bumper, then the show), and a side-loaded
        // subtitle file has one: joined, the player stops at once with IllegalMergeException, so every such episode
        // "failed" and its source was marked down. Its captions are drawn
        // over the picture instead (overlaySubtitles)
        val dash = stream.optString("manifestType") == "dash"
        val subtitles = if (dash) emptyList() else startingSubtitles(stream)

        // an extension stream (marquee-server docs/extensions.md) may be DASH with a Widevine licence URL;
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
        mainStartMs = 0L
        if (dash) overlaySubtitles(stream)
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
            // here while the spot loads
            resumeTo = startMs
            FastIndex.step("resume to $startMs ms: plays from 0 until the spot is ready")
            exo.setMediaItem(item, 0)
        } else if (!isLive) exo.setMediaItem(item, startMs)
        exo.addListener(object : Player.Listener {
            // one line per play when the first subtitle words reach the screen (no text, no address): screenshots
            // of a protected stream are black, so this is how a check can see subtitles showed
            private var cuesSeen = false
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { mainStartMs = mainStart(timeline) }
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
                // debug builds, Fast start: every wait for data after the first picture, for the emulator checks (a rebuffer)
                if (BuildConfig.DEBUG && easy != null && easyFirstPicture) FastIndex.log("${if (state == Player.STATE_BUFFERING) "buffering" else if (state == Player.STATE_READY) "ready" else "state $state"} at ${exo.currentPosition} ms")
                // the player reached a seek's spot before a frame went by: it was ready, no banner, nothing more to wait for
                if (state == Player.STATE_READY && goingSent && goingTo >= 0) arrived()
                // Fast start, after the first picture: while the film waits for data, the side reads step aside (FastIndex.hold)
                easy?.takeIf { easyFirstPicture }?.let { e ->
                    if (state == Player.STATE_BUFFERING) {
                        e.hold = true
                        if (goingTo >= 0 && !goingSent && !stepped) { stepped = true; e.cancelEarly(); FastIndex.log("the film is waiting: the jump's read steps aside") }
                    } else if (state == Player.STATE_READY) {
                        e.hold = false
                        if (stepped) {
                            stepped = false
                            val to = goingTo
                            if (to >= 0 && !goingSent) { FastIndex.log("the film plays again: the jump's read goes again"); e.readAt(e.byteAt(to), spotBytes(e)) { runOnUiThread { spotAnswered(to) } } }
                        }
                    }
                }
                if (state == Player.STATE_READY) {
                    if (!streamLive) showRuntime(exo.duration)
                    // a file that is only a short clip of a longer title is a failed-file clip, whatever its address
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
                    if (!statsOpened && dev.icaruslab.marquee.marquee.Prefs.statsOverlay) {
                        statsOpened = true
                        controls.show()
                        findViewById<View>(R.id.ctl_stats)?.let { it.post { it.performClick() } }
                    }
                }
                // a live channel that stops: its next copy takes over
                if (state == Player.STATE_ENDED && live != null) { if (exo.mediaItemCount > 0) live?.failed(); return }
                if (state == Player.STATE_ENDED) finishWith(ended = true, next = cards.goesOn, auto = true)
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
                // the friendly words on screen do not say why; this line does, for the report
                Timber.tag("MarqueeLog").w(PlayerCause.line(error, exo, cards.upNextShowing))
                live?.let { l ->
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { exo.seekToDefaultPosition(); exo.prepare(); return }
                    Timber.tag("MarqueeLive").w("live player error ${error.errorCodeName}: ${error.cause?.javaClass?.simpleName}")
                    // an HLS playlist whose link has no .m3u8 is read as one file and refused: it plays as HLS
                    val now = exo.currentMediaItem?.localConfiguration
                    if (error.cause is androidx.media3.exoplayer.source.UnrecognizedInputFormatException && now != null && now.mimeType == null) {
                        LiveCushion.hlsLinks += now.uri.toString().substringBefore('?'); l.retrying(); exo.setMediaItem(LiveCushion.item(now.uri.toString())); exo.prepare(); return
                    }
                    if (!l.failed()) { exo.stop(); dev.icaruslab.marquee.marquee.Diagnostics.problem(dev.icaruslab.marquee.marquee.Diagnostics.Kind.PLAYER, "live ${error.errorCodeName}") }
                    return
                }
                // Android takes the decoder back from an app that isn't on screen (the TV asleep, another app in front):
                // the spot is kept and the video is prepared again on coming back
                if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED &&
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) { decoderTaken = true; return }
                lastError = troubleWords(error)
                // the next report explains itself: what was playing, and whether the maker was at work
                if (error.errorCode / 1000 == 4) (error as? androidx.media3.exoplayer.ExoPlaybackException)?.let { x ->
                    val f = if (x.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER) x.rendererFormat else null
                    val decoder = (x.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException)?.codecInfo?.name
                        ?: (x.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException)?.codecInfo?.name
                    Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).w("player ${error.errorCodeName}: ${f?.sampleMimeType} ${f?.codecs} ${f?.width}x${f?.height}, decoder $decoder, maker ${if (maker == null) "not started" else "started"}")
                }
                // a dead source: no other app, no waiting; Play marks it and tries the next one
                // (a film or episode that already showed a picture is not dead: an error then keeps its retries and says why it stopped)
                if (!judged() || !firstFrameSeen) deadReason(error, in503)?.let { sourceDead(it); return }
                // anything that fails before the first picture (an HTTP error, a reset, bytes the decoder can't use) is dead
                if (early()) { sourceDead(lastError ?: "failed before the picture"); return }
                if (retryDecode(error, exo)) return
                finishWith(error = lastError)
            }

            // a seek before the first picture starts the wait again
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                // the viewer moved the timeline while the resume's spot loads: it stays where they put it (R7)
                if (reason == Player.DISCONTINUITY_REASON_SEEK) { if (!jumping && goingTo >= 0) cancelWait("another seek"); jumping = false }
                if (BuildConfig.DEBUG && easy != null) { FastIndex.log("position ${oldPosition.positionMs} -> ${newPosition.positionMs} ms (reason $reason)"); easyLanding = true }
                if (reason == Player.DISCONTINUITY_REASON_SEEK && early()) armDeadWatch()
                // the film was moved: playback needs the line at once
                if (reason == Player.DISCONTINUITY_REASON_SEEK) reads?.hold("seek")
            }

            override fun onRenderedFirstFrame() {
                firstPicture()
                easyPicture()
                // a film or episode's first picture: Play says "Playing ..." after a fallback, and the source is not dead
                if (!isLive && stream.optString("videoId").isNotEmpty()) { note("first frame at ${player?.currentPosition} ms"); PlaybackBus.listener?.onFirstFrame() }
                if (isLive && LogFile.debugLogging) Timber.tag("MarqueeLive").d("live first frame at ${android.os.SystemClock.uptimeMillis()}")
                if (isLive) { liveFramed = true; live?.pictured() }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                ticks.removeCallbacks(screensaver)
                dim?.animate()?.cancel()
                dim?.alpha = 0f
                val min = dev.icaruslab.marquee.marquee.Prefs.screensaverMin
                if (!isPlaying && min > 0 && exo.playbackState == Player.STATE_READY) ticks.postDelayed(screensaver, min * 60_000L)
            }
        })
        if (isLive) {
            playerView.setKeepContentOnPlayerReset(true)
            live = dev.icaruslab.marquee.marquee.LiveOverlay(this, findViewById(android.R.id.content), object : dev.icaruslab.marquee.marquee.LiveOverlay.Host {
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
                    ticks.removeCallbacks(cushionTick)
                    ticks.postDelayed(cushionTick, 1_000)
                }
                override fun behindMs() = behindLive()
                override fun smoothMs() = LiveCushion.smoothMs()
                override fun now() = liveNow()
                override fun showMenu() { controls.show() }
                override fun showInfo() { controls.showInfo() }
                override fun leave() { finishWith() }
                override fun browse(key: String) {
                    // a page picked from the side menu: the channel stops and the one Home under it shows that page,
                    // with the rows it already has (never a second Home loaded from scratch)
                    startActivity(android.content.Intent(this@PlayerActivity, dev.icaruslab.marquee.marquee.HomeActivity::class.java).putExtra("page", key).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finishWith()
                }
                override fun flash(text: String) {
                    notice.text = text
                    notice.visibility = View.VISIBLE
                    ticks.removeCallbacks(hideNotice)
                    ticks.postDelayed(hideNotice, 3_000)
                }
            }, sportsStart = sportsGame, sportsAt = stream.optInt("sportsAt", -1)).also { it.start() }
        } else {
            exo.prepare()
            exo.playWhenReady = true
            easy?.start()
            easy?.let { e -> e.whenIndexed { runOnUiThread { if (easy === e) resync() } } }
            if (BuildConfig.DEBUG && easy != null) exo.setVideoFrameMetadataListener { pts, _, _, _ -> if (easyLanding) { easyLanding = false; FastIndex.log("seek landed: first frame shown is ${pts / 1000} ms") } }
            armDeadWatch()
        }
        ticks.postDelayed(reportProgress, PROGRESS_INTERVAL_MS)
        if (showClock) ticks.post(updateClock)
        cards.start()
        ticks.post(peerStatus)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // Back drops a spot being scrubbed to, closes an open panel, then hides the controls, then leaves the player (the position is kept)
            override fun handleOnBackPressed() {
                if (controls.cancelScrub()) return
                if (controls.closePanel()) return
                if (controls.visible) { controls.hide(); return }
                // a seek waiting for its spot, its banner the only thing left on screen: Back stays here (a second Back leaves as usual)
                if (goingTo >= 0) { cancelWait("Back"); return }
                // a Back meant for the controls that lands just after they hid on their own does nothing
                //; a second Back leaves as usual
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
                if (!exo.isPlaying) ticks.postDelayed(screensaver, dev.icaruslab.marquee.marquee.Prefs.screensaverMin * 60_000L)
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
            if (mediaKey(exo, event.keyCode)) return true
            // OK presses Skip while it's up (and the controls aren't)
            if (cards.skipShowing && !controls.visible && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) {
                cards.skipNow()
                return true
            }
            if (controls.panelKey(event.keyCode)) return true
            if (controls.visible) controls.poke()
            // The up next card's buttons take the remote
            if (cards.upNextShowing) return super.dispatchKeyEvent(event)
            if (!controls.visible) {
                when (event.keyCode) {
                    // Left/Right bring up the timeline and move along it (faster the longer they're held);
                    // the key goes on to the timeline, which takes it from here
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> { controls.scrub(); return super.dispatchKeyEvent(event) }
                    // OK shows the info card: the controls with Info open
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { controls.showInfo(); return true }
                    // Up brings the controls up on the timeline; Down on the buttons (pause from play, or the remote's play/pause key)
                    KeyEvent.KEYCODE_DPAD_UP -> { controls.scrub(); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { controls.show(); return true }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** The remote's media keys (and a keyboard's space): play/pause, and the seek steps; a pause shows the bar */
    private fun mediaKey(exo: ExoPlayer, code: Int): Boolean {
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> exo.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { exo.pause(); controls.show() }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { exo.playWhenReady = !exo.playWhenReady; controls.show() }
            KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-1)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(+1)
            else -> return false
        }
        return true
    }

    private fun focusName(v: View?): String =
        if (v == null) "none" else if (v.id != View.NO_ID) try { resources.getResourceEntryName(v.id) } catch (err: Exception) { LogFile.failed("PlayerActivity", err); v.javaClass.simpleName } else v.javaClass.simpleName // why: an unreadable value reads as the default

    /**
     * The tracks a video starts with. Audio: the page's audio language (Stremio's Settings → Player), for files with
     * several. Subtitles: the page's subtitle language, when "Subtitles when a video starts" is on (the page then also
     * marks the file to start with); none when Settings → Subtitles is Off, forced ones included.
     */
    private fun startingTracks(exo: ExoPlayer, stream: JSONObject) {
        val voice = stream.optString("audioLanguage").takeIf { it.isNotEmpty() }
        val words = stream.optString("subtitleLanguage").takeIf { it.isNotEmpty() }
        val wanted = exo.trackSelectionParameters.buildUpon()
        wanted.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        wanted.setSelectUndeterminedTextLanguage(false)
        wanted.setPreferredTextLanguage(words)
        voice?.let { wanted.setPreferredAudioLanguage(it) }
        if (stream.optBoolean("subsOff")) wanted.setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT or C.SELECTION_FLAG_FORCED)
        exo.trackSelectionParameters = wanted.build()
    }

    /** The subtitle files the page sent with the stream ({url, lang, label, mime, start}), each with an id to find it by */
    private fun startingSubtitles(stream: JSONObject): List<MediaItem.SubtitleConfiguration> {
        val list = stream.optJSONArray("subtitles") ?: return emptyList()
        val out = ArrayList<MediaItem.SubtitleConfiguration>()
        for (n in 0 until list.length()) {
            val file = list.optJSONObject(n) ?: continue
            val link = file.optString("url")
            if (link.isEmpty()) continue
            val id = "start-$n"
            subIds[link] = id
            val lang = file.optString("lang")
            out += MediaItem.SubtitleConfiguration.Builder(Uri.parse(link))
                .setId(id)
                .setLabel(file.optString("label").ifEmpty { lang })
                .setLanguage(lang.ifEmpty { null })
                .setMimeType(file.optString("mime").ifEmpty { SubtitleLook.mimeOf(link) })
                .setSelectionFlags(if (file.optBoolean("start")) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
        return out
    }

    /** Where the show starts in a stream in parts (a short intro, then the show): its caption files are timed from there */
    @Volatile private var mainStartMs = 0L

    /** The start of the longest part of the stream, 0 for a stream in one part */
    private fun mainStart(t: androidx.media3.common.Timeline): Long {
        if (t.isEmpty || t.periodCount < 2) return 0L
        val w = t.getWindow(0, androidx.media3.common.Timeline.Window())
        val p = androidx.media3.common.Timeline.Period()
        var longest = -1L
        var at = 0L
        for (i in w.firstPeriodIndex..w.lastPeriodIndex) {
            t.getPeriod(i, p)
            if (p.durationMs > longest) { longest = p.durationMs; at = p.positionInWindowMs }
        }
        return at.coerceAtLeast(0L)
    }

    /**
     * A DASH stream's own caption files, drawn over the picture ([SubOverlay]) rather than joined to the video:
     * listed under Subtitles, and the one in Settings' language (or marked to start) turned on
     */
    private fun overlaySubtitles(stream: JSONObject) {
        val exo = player ?: return
        val source = subSource ?: return
        val list = stream.optJSONArray("subtitles") ?: return
        val files = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { it.optString("url").isNotEmpty() }
        val name = stream.optString("name").ifEmpty { "Source" }
        val subs = files.map { FoundSub(it.optString("url"), it.optString("lang"), name, matched = true, loaded = true) }
        addedSubs += subs
        val want = stream.optString("subtitleLanguage")
        fun lang3(l: String) = try { java.util.Locale.forLanguageTag(l).isO3Language } catch (err: Exception) { LogFile.failed("PlayerActivity.lang3", err); l } // why: an unreadable value reads as the default
        val first = files.indexOfFirst { (want.isNotEmpty() && lang3(it.optString("lang")) == lang3(want)) || it.optBoolean("start") }
        if (first < 0) return
        val sub = subs[first]
        val mime = files[first].optString("mime").ifEmpty { SubtitleLook.mimeOf(sub.url) }
        lifecycleScope.launch {
            val parsed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SubOverlay.load(source, sub.url, mime) }
            if (player !== exo || parsed == null) return@launch
            parsedSubs[sub.url] = parsed
            showOwn(sub, parsed)
            Timber.tag("MarqueeSubs").i("captions over the picture: ${parsed.lines.size} lines, show starts at ${mainStartMs} ms")
        }
    }

    /** Moves the subtitles by [byMs] and returns where they are now */
    // the new timing shows from the next line: a seek to redraw the current one would restart the picture
    private fun moveSubtitles(byMs: Long): Long = (subtitleDelayMs + byMs).also { subtitleDelayMs = it }

    /** Moves the sound by [byMs] and returns where it is now; a seek to the same spot makes the sink take the new offset at once */
    private fun moveAudio(byMs: Long): Long {
        if (byMs == 0L) return audioDelayMs
        audioDelayMs += byMs
        player?.let { it.seekTo(it.currentPosition) }
        return audioDelayMs
    }

    /** The bar's buttons sized for the screen's width */
    private fun fitControls() = controls.fit(resources.configuration.screenWidthDp)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::controls.isInitialized) controls.fit(newConfig.screenWidthDp)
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
            ticks.postDelayed({ player?.let { Timber.tag("MarqueeSeek").d("position ${it.currentPosition} ms") } }, 3_000)
        }
        // No pop-up: the controls come up with the timeline, which shows where it went
        if (::controls.isInitialized) controls.scrub()
    }

    // ---- Fast start: every seek waits for its spot ----

    /**
     * Every seek goes here. Not Fast start: straight there. Fast start: the spot is read early while the film plays on;
     * a spot already in the player's buffer goes straight there. With the index in, the player goes at once too.
     * If the spot (a few seconds of it; with the index in, the player) is not there within one frame of the video,
     * the banner says where it's going (the player is brought back here to play on) and the jump comes when they are.
     */
    private fun goTo(to: Long) {
        val exo = player ?: return
        val e = easy
        if (goingTo >= 0) cancelWait("a new seek")
        if (e == null) { exo.seekTo(to); return }
        val from = exo.currentPosition
        // already in the player's buffer: ready
        if (to >= from && to <= exo.bufferedPosition) { FastIndex.log("seek to $to ms: in the buffer, straight there"); jumping = true; exo.seekTo(to); return }
        val byte = e.byteAt(to)
        if (byte < 0) { FastIndex.log("seek to $to ms: no byte for it, straight there"); jumping = true; guessed = !e.ready; exo.seekTo(to); return }
        goingTo = to; goingFrom = from; goingSince = android.os.SystemClock.elapsedRealtime()
        goingSent = e.ready
        FastIndex.log("seek to $to ms from $from ms: ${if (e.ready) "index in, the player goes now" else "final index not available yet, the spot is read first"}")
        e.readAt(byte, spotBytes(e)) { runOnUiThread { spotAnswered(to) } }
        if (goingSent) { jumping = true; guessed = false; exo.seekTo(to) }
        ticks.postDelayed(late, frameMs())
    }

    /** How much of a jump's spot must be in before the film goes there */
    private fun spotBytes(e: FastIndex) = e.bytesFor(maxOf(dev.icaruslab.marquee.marquee.Prefs.startAfterS, SPOT_MIN_S))

    /** One frame of the video (its own frame rate); 0 when the player does not know it yet */
    private fun frameMs(): Long = player?.videoFormat?.frameRate?.takeIf { it > 0f }?.let { (1000f / it).toLong() } ?: 0L

    /** A frame went by and the spot is not there: the film plays on here, the banner says where it's going */
    private val late = Runnable {
        val exo = player ?: return@Runnable
        val to = goingTo
        if (closed || to < 0) return@Runnable
        if (goingSent) {
            if (exo.playbackState == Player.STATE_READY) { arrived(); return@Runnable }
            FastIndex.log("the player is buffering at $to ms: back to $goingFrom ms while the spot is read")
            goingSent = false
            jumping = true
            exo.seekTo(goingFrom)
        }
        FastIndex.step("banner: getting you to $to ms; the film plays on from ${exo.currentPosition} ms")
        showWait(to)
    }

    /** The spot holds a few seconds of the film: jump there (quick now: the server has it) */
    private fun spotAnswered(to: Long) {
        val exo = player ?: return
        if (closed || goingTo != to) return
        ticks.removeCallbacks(late)
        val banner = waitShown
        FastIndex.log("spot answered ${android.os.SystemClock.elapsedRealtime() - goingSince} ms after the seek: ${if (goingSent) "the player is there" else "jump to $to ms"}${if (banner) " (banner was up)" else " (no banner)"}")
        val sent = goingSent
        goingTo = -1; goingSent = false; stepped = false
        hideWait()
        if (!sent) {
            val e = easy
            FastIndex.step("jump to $to ms ${if (e?.ready == true) "by the index" else "by a byte guess"}")
            jumping = true; guessed = e?.ready != true; exo.seekTo(to)
        }
    }

    /**
     * The index is in: a film that landed by a byte guess goes again to where it is, by the index. It is the seek a
     * rewind makes, from the buffer, so the sound and the picture start again together (the guessed landing's
     * sound can sit a little off the picture until a seek).
     */
    private fun resync() {
        val exo = player ?: return
        if (closed || !guessed || goingTo >= 0) return
        guessed = false
        FastIndex.step("index in: the film goes again to ${exo.currentPosition} ms by the index")
        jumping = true
        exo.seekTo(exo.currentPosition)
    }

    /** The player reached the spot itself, inside a frame */
    private fun arrived() {
        FastIndex.log("the player reached $goingTo ms ${android.os.SystemClock.elapsedRealtime() - goingSince} ms after the seek (no banner)")
        ticks.removeCallbacks(late)
        goingTo = -1; goingSent = false; stepped = false
        easy?.cancelEarly()
        hideWait()
    }

    /** Back (or another seek): the jump is off, the film plays on from here */
    private fun cancelWait(why: String) {
        if (goingTo < 0) return
        FastIndex.log("seek to $goingTo ms cancelled: $why")
        ticks.removeCallbacks(late)
        if (goingSent) { jumping = true; player?.seekTo(goingFrom) }
        goingTo = -1; goingSent = false; stepped = false
        easy?.cancelEarly()
        hideWait()
    }

    /** Whether the jump is shown on the timeline (the spot did not come within a frame) */
    private var waitShown = false

    private fun showWait(to: Long) { waitShown = true; if (::controls.isInitialized) controls.jump(to) }

    private fun hideWait() { if (!waitShown) return; waitShown = false; if (::controls.isInitialized) controls.jump(null) }

    /** Every first picture after a load; the film's first one starts a Fast start resume that the index did not beat */
    private fun easyPicture() {
        val exo = player ?: return
        if (easy == null) return
        if (easyFirstPicture) { FastIndex.step("picture at ${exo.currentPosition} ms"); return }
        easyFirstPicture = true
        FastIndex.step("first picture at ${exo.currentPosition} ms")
        val to = resumeTo
        if (to < 0) return
        resumeTo = -1
        goTo(to)
    }

    private fun toast(text: String) {
        notice.text = text
        notice.visibility = View.VISIBLE
        ticks.removeCallbacks(hideNotice)
        ticks.postDelayed(hideNotice, 3500)
    }

    /** Where a film or episode is, for the page (Continue watching); Live TV has no place to keep */
    private fun report() {
        val p = player?.takeIf { live == null } ?: return
        val length = if (p.duration == C.TIME_UNSET) 0L else p.duration
        PlaybackBus.listener?.onProgress(p.currentPosition, length, !p.isPlaying)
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
        ticks.removeCallbacks(deadWatchdog)
    }

    /** No first picture within [deadAfterMs] of the start (or of a seek before it): dead, however it is waiting */
    private val deadWatchdog = Runnable {
        if (closed || firstFrameSeen || deadHeld || !judged()) return@Runnable
        // the app is away or the viewer paused: nothing says the source is slow, look again later (the Sources panel is not away)
        if (!overlayUp && (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || player?.playWhenReady == false)) { armDeadWatch(); return@Runnable }
        sourceDead("no picture in ${deadAfterMs / 1000} s")
    }

    private fun armDeadWatch() {
        ticks.removeCallbacks(deadWatchdog)
        // PROPOSED (change 4): a Fast start file is not judged dead by the clock; a cold spot can take minutes (R7)
        if (early() && easy == null) ticks.postDelayed(deadWatchdog, deadAfterMs)
    }

    /** A decoder failed during the film: the maker gives its own back, and the film goes on from the same spot, once */
    private fun retryDecode(error: PlaybackException, exo: ExoPlayer): Boolean {
        val decoding = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
        if (!decoding || decodeRetried || closed) return false
        decodeRetried = true
        val old = maker
        val format = (error as? androidx.media3.exoplayer.ExoPlaybackException)?.takeIf { it.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER }?.rendererFormat
        if (old?.onChip == true && format?.sampleMimeType?.startsWith("audio/") != true)
            dev.icaruslab.marquee.marquee.Prefs.setOnQuiet(dev.icaruslab.marquee.marquee.ScrubMaker.NO_CHIP, true)
        old?.stop()
        maker = null
        Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).w("player: trying again from ${exo.currentPosition} ms, the maker ${if (old?.onChip == true) "held the video decoder" else "did not hold the video decoder"}")
        lifecycleScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { old?.join() }
            if (closed) return@launch
            exo.prepare()
            if (old != null) remake?.invoke()
        }
        return true
    }

    private fun note(text: String) { if (LogFile.debugLogging) Timber.tag("MarqueeFallback").d(text) }

    /** The Sources button, and a last try found dead: the title page's Sources panel opens over the video */
    fun openSources() {
        if (closed || overlayUp || live != null) return
        val intent = dev.icaruslab.marquee.marquee.Play.sourcesIntent(this) ?: return
        overlayUp = true
        note("sources panel opened")
        startActivity(intent)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /**
     * The source is dead: taken down, a fake, or a failed-file clip. No waiting, no retries.
     * It closes with the "dead" mark and Play tries the next source from this spot. The exceptions: the Sources panel
     * is up (it decides; closing under it would start another player over it), and the last try (Play has said so:
     * the player holds, nothing plays, and the panel opens so a source is picked).
     */
    private fun sourceDead(why: String) {
        if (closed || deadHeld) return
        val host = try { Uri.parse(playUrl).host } catch (err: Exception) { LogFile.failed("PlayerActivity.sourceDead", err); null } // why: an unreadable value reads as the default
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
                val row = c.scrubbingLine()
                val kind = row.replace(digits, "#")
                if (kind != rowKind) { rowKind = kind; Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("scrubbing rows: $row") }
                ticks.postDelayed(this, 500)
            }
        }
        ticks.post(tick)
    }

    private fun gateReads(exo: ExoPlayer, r: dev.icaruslab.marquee.marquee.SourceReads, c: PlayerControls) {
        var full = 0
        var waitTicks = 0
        var rowKind = ""
        val digits = Regex("\\d+")
        var byPause = false
        val tick = object : Runnable {
            override fun run() {
                if (closed) return
                // turned Off while this film plays: the maker stops and gives its decoder back
                if (dev.icaruslab.marquee.marquee.ScrubMaker.off) { maker?.stop(); maker = null; c.rebuildThumbs = null; c.thumbs = null; c.makerProgress = null; c.makerNote = null; c.barNote = null; c.makerStatus = "Off in Settings"; return }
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
                val row = c.scrubbingLine()
                // while making waits, a changed count is logged too (none should be made then)
                val kind = if (row.endsWith("waiting for buffer")) row else row.replace(digits, "#")
                if (kind != rowKind) { rowKind = kind; Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("scrubbing rows: $row") }
                // the maker's wait is never silent: how far the buffer is when it starts waiting, then every 15 s
                if (!r.clear && exo.playbackState == Player.STATE_READY && !c.scrubbing && waitTicks++ % 60 == 0)
                    Timber.tag(dev.icaruslab.marquee.marquee.SourceReads.TAG).i("waiting: buffer $ahead ms of $target, memory $used of $cap bytes")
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
                ticks.postDelayed(this, 250)
            }
        }
        ticks.post(tick)
    }

    /** Closes the player and says how it went ([positionMs]/[durationMs]: where another app left it, instead of this one) */
    private fun finishWith(ended: Boolean = false, error: String? = null, next: Boolean = false, positionMs: Long? = null, durationMs: Long? = null, auto: Boolean = false, dead: Boolean = false, switch: Boolean = false) {
        if (closed) return
        closed = true
        val exitAt = android.os.SystemClock.uptimeMillis()
        if (LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit start at $exitAt")
        val exo = player
        val known = exo?.duration?.takeIf { it != C.TIME_UNSET } ?: 0L
        val duration = if (durationMs != null && durationMs > 0) durationMs else known
        val position = when { ended -> duration; positionMs != null -> positionMs; else -> exo?.currentPosition ?: 0L }
        // Leaving: the picture and sound stop first, before anything is kept.
        // stop() lets the codecs go on the player's own thread, so release() in onDestroy no longer waits on them.
        // Another video follows (Next, a source picked in the panel, a dead source's next one): the player is
        // released outright, so the next one gets the TV's one 4K decoder (as yieldDecoder does for Live TV). The
        // release is posted (this can run inside the player's own listener) ahead of the next play, which Play
        // starts from a coroutine posted after it.
        exo?.let {
            it.stop()
            if (next || switch || dead) { player = null; android.os.Handler(mainLooper).post { exo.release() } }
        }
        if (LogFile.debugLogging) Timber.tag("MarqueeExit").d("player stopped at ${android.os.SystemClock.uptimeMillis()}")
        maker?.stop()
        images?.stop()
        reads?.close()
        easy?.close()
        ticks.removeCallbacksAndMessages(null)
        if (::cards.isInitialized) cards.stop()
        if (::controls.isInitialized) controls.release()
        if (live == null) PlaybackBus.closed(position, duration, ended, error, next, auto, dead, switch)
        val finishAt = android.os.SystemClock.uptimeMillis()
        // a recreate() (Live TV coming back after its page was unloaded) destroys this instance on the same
        // activity record, so finishing here would also close the new instance just built on it
        if (!isChangingConfigurations) finish()
        if (LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit work ${finishAt - exitAt} ms, then finish() ${android.os.SystemClock.uptimeMillis() - finishAt} ms")
    }

    override fun onPause() {
        val t = android.os.SystemClock.uptimeMillis()
        super.onPause()
        try { paused() } finally { if (closed && LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit pause ${android.os.SystemClock.uptimeMillis() - t} ms") }
    }
    private fun paused() {
        // Leaving the app (Home button) pauses;
        // the progress so far is kept
        // Live TV too: anything opened over it stops it; only Live's own panels, drawn in this page, keep it playing
        // (the Sources panel over the video is not leaving: the video plays on behind it)
        if (!overlayUp) player?.pause()
        // closed: the close already kept the spot; a second report here sent it all again (and a Trakt pause after the stop)
        if (!closed) report()
    }

    /**
     * Live TV: covered completely (an opaque page, a film, the Home button) it pauses, and only then,
     * coming back, does it start again at live.
     * Behind a see-through page it keeps playing, and coming back touches nothing: no seek, no
     * prepare, so the buffer it built stays
     */
    private var liveLeft = false
    override fun onStop() {
        val t = android.os.SystemClock.uptimeMillis()
        super.onStop()
        try { stopped() } finally { if (closed && LogFile.debugLogging) Timber.tag("MarqueeExit").d("exit stop ${android.os.SystemClock.uptimeMillis() - t} ms") }
    }
    private fun stopped() {
        // covered: the checks and the link stats stop with the picture, and start again on return
        if (live != null) { player?.pause(); liveLeft = true; live?.hold(true); ticks.removeCallbacks(cushionTick) }
        // Home or TV off is leaving, not an interruption: Marquee won't reopen this video by itself
        if (!isChangingConfigurations && !closed) PlaybackBus.left()
    }
    override fun onResume() {
        super.onResume()
        // back from the Sources panel: a pick plays from this spot; with none, a source found dead meanwhile carries on
        if (overlayUp) {
            overlayUp = false
            val pick = dev.icaruslab.marquee.marquee.Play.switchTo
            if (pick != null) { note("pick from the panel, playing it from ${player?.currentPosition} ms"); finishWith(switch = true) }
            else if (deadHeld) finishWith(error = lastError, dead = !deadFinal)
        }
        if (liveReleased) { recreate(); return }
        val exo = player ?: return
        if (decoderTaken) { decoderTaken = false; exo.prepare() }
        if (live == null) return
        if (liveLeft) {
            liveLeft = false
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("live resumed at live")
            live?.hold(false); ticks.postDelayed(cushionTick, 1_000)
            if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
            exo.seekToDefaultPosition()
            exo.play()
        } else if (!exo.playWhenReady) { exo.seekToDefaultPosition(); exo.play() }
    }

    /**
     * Live TV behind a film that is starting: release the player outright. stop() let the codec go on the
     * player's own thread, after the film had already asked for the TV's one 4K decoder, so the film
     * sometimes got a software decoder and closed. release() returns only once the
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

    /** Settings → Match frame rate: the TV's mode with the film's rate (24p for films), same resolution, where it has one */
    private var frameRateMatched = false
    private fun matchFrameRate(fps: Float) {
        if (frameRateMatched || fps <= 0f || !dev.icaruslab.marquee.marquee.Prefs.matchFrameRate || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        frameRateMatched = true
        @Suppress("DEPRECATION") val display = windowManager.defaultDisplay
        val now = display.mode
        val same = display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        val pick = same.firstOrNull { kotlin.math.abs(it.refreshRate - fps) < 0.05f }
            ?: same.firstOrNull { kotlin.math.abs(it.refreshRate - fps * 2) < 0.1f } ?: return
        Timber.tag("MarqueeFrameRate").i("video ${fps} fps: mode ${now.refreshRate} Hz -> ${pick.refreshRate} Hz")
        if (pick.modeId != now.modeId) window.attributes = window.attributes.apply { preferredDisplayModeId = pick.modeId }
    }

    /** Subtitles in Marquee's look (unless Stremio's came with the stream), kept on screen whatever the zoom */
    private fun subtitlesOnScreen() {
        val lines = playerView.subtitleView ?: return
        if (!styled) {
            subtitleSize = dev.icaruslab.marquee.marquee.Prefs.subtitleSize
            subStyle(SubtitleLook.ours(dev.icaruslab.marquee.marquee.Prefs.subtitleBox))
            lines.setFractionalTextSize(subtitleSize)
            lines.setBottomPaddingFraction(0.03f)
        }
        lines.setApplyEmbeddedFontSizes(false)
        SubtitleLook.keepOnScreen(playerView)
    }

    override fun onDestroy() {
        if (!closed) finishWith()
        ticks.removeCallbacksAndMessages(null)
        if (::cards.isInitialized) cards.stop()
        if (PlaybackBus.player === this) PlaybackBus.player = null
        if (liveOne?.get() === this) liveOne = null
        if (::zoom.isInitialized) zoom.release()
        if (::controls.isInitialized) controls.release()
        liveSources?.release()
        live?.release()
        overlay?.release().also { overlay = null }
        player?.release().also { player = null }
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
    fun subDimOn() = SubDimMemory.get(this, titleKey) ?: dev.icaruslab.marquee.marquee.Prefs.subtitleHdrDim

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
        val look = SubtitleLook.stremio(style)
        styled = true
        subStyle(look.caption)
        subtitleSize = look.sizeFraction
        SubtitleLook.apply(view, look)
    }

    /** The total runtime under the name at the top: on its own for a film, after the episode for a show ("S4 E11 · The Contest · 23m") */
    private fun showRuntime(duration: Long) {
        if (duration == C.TIME_UNSET || duration <= 0) return
        val line = findViewById<TextView>(R.id.top_title_episode) ?: return
        val episode = currentStream?.let { it.optString("subtitle").ifEmpty { it.optString("episode") } }.orEmpty()
        val min = ((duration + 30_000L) / 60_000L).coerceAtLeast(1L)
        val runtime = if (min >= 60) (if (min % 60 == 0L) "${min / 60}h" else "${min / 60}h ${min % 60}m") else "${min}m"
        line.text = if (episode.isEmpty()) runtime else "$episode · $runtime"
        line.visibility = View.VISIBLE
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
        /** A Fast start jump waits until its spot holds this much of the film (or Settings' "Start playing after", if longer) */
        private const val SPOT_MIN_S = 5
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
        dev.icaruslab.marquee.marquee.Prefs.init(context)
        val prefs = dev.icaruslab.marquee.marquee.Prefs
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

/** Thrown when a link opens to a "this file is gone" clip: the source is dead, and trying again will not change it */
class DeadSourceException(message: String) : java.io.IOException(message)

/** An add-on may answer a dead file with a redirect to a short clip such as /videos/failed_infringement_v2.mp4 */
private val FAILED_CLIP = Regex("""/videos/[a-z_]+_v\d+\.mp4$""")

/**
 * Why a load error means the source is dead, or null when it may still come right (a timeout, a dropped connection:
 * those keep their retries). Dead: the failed-file clip, any 404 or 410, a 503 answered [run503] times in a row (3),
 * and a 5xx whose body says a release isn't playable.
 */
@OptIn(UnstableApi::class)
internal fun deadReason(error: Throwable?, run503: Int = 0): String? {
    var t = error
    while (t != null) {
        if (t is DeadSourceException) return t.message
        if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            val code = t.responseCode
            if (code == 404 || code == 410) return "HTTP $code"
            // a host that answers 503 three times in a row is not coming back
            if (code == 503 && run503 >= 3) return "HTTP 503 three times in a row"
            // the wording, as a backup: "tried 3 release(s), none playable", "No playable release found",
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

/** Opens like the data source it wraps, then turns a failed-file clip (the address it ended up at) into a [DeadSourceException] */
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
            throw DeadSourceException("failed-file clip (from $host)")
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
