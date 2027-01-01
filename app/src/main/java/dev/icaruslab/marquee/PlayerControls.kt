package dev.icaruslab.marquee

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import dev.icaruslab.marquee.marquee.Prefs
import dev.icaruslab.marquee.player.SidePanel
import dev.icaruslab.marquee.marquee.label
import androidx.lifecycle.lifecycleScope
import coil3.load
import kotlinx.coroutines.launch
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import timber.log.Timber
import dev.icaruslab.marquee.marquee.LogFile

/** The player page's on-screen controls, as the page drives them */
interface Controls {
    val panelOpen: Boolean // a side menu or the stats are open
    val visible: Boolean // up on screen (a jump label alone on the timeline doesn't count)
    /** Uptime (ms) of the last time they went away by themselves, for Back's grace window */
    val hiddenAt: Long get() = 0L
    fun show()
    fun hide()
    /** What a single OK shows: the controls with Info open */
    fun showInfo() = show()
    /** The controls with the remote on the timeline, ready to move along it */
    fun scrub() = show()
    /** A jump waiting for its spot (ms) drawn on the timeline, which stays up meanwhile; null clears it */
    fun jump(to: Long?) {}
    /** Any key: stay up a while longer */
    fun poke()
    /** Back while the timeline is being moved: the spot is dropped and the video stays where it is; true if there was one */
    fun cancelScrub(): Boolean = false
    /** Back: steps out of an open menu; true if there was one */
    fun closePanel(): Boolean
    fun panelKey(code: Int): Boolean // a key while a menu is open; true if the menu used it
    fun release() // stops every timer
    fun fit(widthDp: Int) // sizes the buttons for the screen
}

/**
 * Marquee's player controls, worked by remote: back and the title at the top; at the bottom the timeline, playback
 * info and chapters on the left, restart, play and next in the middle, and stats, subtitles, the gear, sources and another player on the right.
 */
@OptIn(UnstableApi::class)
class PlayerControls(
    private val exo: ExoPlayer, private val activity: PlayerActivity, private val playerView: PlayerView,
    private val sound: dev.icaruslab.marquee.player.VoiceLift,
    private val zoom: dev.icaruslab.marquee.player.Framing,
    /** Moves the subtitles by the given ms and answers the total shift */
    private val subtitleDelay: (Long) -> Long,
    /** Moves the sound by the given ms (positive = later) and answers the total shift */
    private val audioDelay: (Long) -> Long,
    private val clock: View?, // the clock in the corner; null when Settings hides it
    accent: Int, hasNext: Boolean,
    private val leave: (Boolean) -> Unit, // close; true: on to the next episode, or back to live
) : Controls {
    private val root: View = activity.findViewById(R.id.controls)
    /** The stats and the side menus sit over the whole player page */
    private val page = root.parent as android.widget.FrameLayout
    private val ticker = Handler(Looper.getMainLooper())
    private val side = dev.icaruslab.marquee.player.SidePanel(activity, page) { poke() }
    private val line: dev.icaruslab.marquee.player.Timeline = activity.findViewById(R.id.seek_line)
    private val play = activity.findViewById<ImageButton>(R.id.ctl_play)
    private val timeLeft = activity.findViewById<TextView>(R.id.time_left)
    private val timeNow = activity.findViewById<TextView>(R.id.time_now)
    /** What's playing, for the Info button: read off the main thread, shown when it arrives */
    class Info(val poster: String, val title: String, val parts: List<String>, val desc: String, val people: String, val logo: Boolean = false, val genres: List<String> = emptyList())
    var info: (suspend () -> Info?)? = null
    private val infoBox: View = activity.findViewById(R.id.info_box)

    init {
        // the dark fade reaches past the top of the controls, so the Info text sits on it, not on bright video;
        // it stays a gradient with no edge
        val scrim = activity.findViewById<View>(R.id.controls_scrim)
        val base = (240 * activity.resources.displayMetrics.density).toInt()
        val past = (120 * activity.resources.displayMetrics.density).toInt()
        activity.findViewById<View>(R.id.controls_bottom).addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val want = maxOf(base, bottom - top + past)
            if (scrim.layoutParams.height != want) scrim.post {
                scrim.layoutParams = scrim.layoutParams.apply { height = want }
                if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("scrim ${want}px for controls ${bottom - top}px")
            }
        }
    }
    private var lastInfo: Info? = null
    private var infoJob: kotlinx.coroutines.Job? = null
    /** The Info line (date, rating, runtime, genre chips): the same line as the title pages, in place of the old text line */
    private val infoMeta: dev.icaruslab.marquee.marquee.MetaLine by lazy {
        val old = activity.findViewById<TextView>(R.id.info_line)
        val box = old.parent as ViewGroup
        dev.icaruslab.marquee.marquee.MetaLine(activity, 14f).also {
            old.visibility = View.GONE
            box.addView(it.view, box.indexOfChild(old), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (4 * activity.resources.displayMetrics.density).toInt() })
        }
    }

    /** Info: the controls grow upward with what's playing (poster, date, rating, description, starring); again shuts it */
    private fun toggleInfo() {
        if (infoBox.visibility == View.VISIBLE) { infoShown(false); Prefs.setOn(INFO_KEY, false); return }
        Prefs.setOn(INFO_KEY, true)
        val get = info ?: return
        infoJob?.cancel()
        infoJob = activity.lifecycleScope.launch {
            val i = try { get() } catch (err: Exception) { LogFile.failed("PlayerControls.toggleInfo", err); null } ?: return@launch // why: no answer leaves this part out; the screen shows what it has
            lastInfo = i
            val poster = activity.findViewById<android.widget.ImageView>(R.id.info_poster)
            poster.visibility = if (i.poster.isNotEmpty()) View.VISIBLE else View.GONE
            poster.scaleType = if (i.logo) android.widget.ImageView.ScaleType.FIT_CENTER else android.widget.ImageView.ScaleType.CENTER_CROP
            if (i.poster.isNotEmpty()) poster.load(i.poster)
            fun put(id: Int, text: String, color: Int) = activity.findViewById<TextView>(id).apply { this.text = text; setTextColor(color); visibility = if (text.isEmpty()) View.GONE else View.VISIBLE }
            put(R.id.info_title, i.title, dev.icaruslab.marquee.marquee.Ui.TEXT)
            infoMeta.set(i.parts, genres = i.genres)
            infoMeta.view.visibility = if (i.parts.any { it.isNotBlank() } || i.genres.isNotEmpty()) View.VISIBLE else View.GONE
            put(R.id.info_desc, i.desc, dev.icaruslab.marquee.marquee.Ui.TEXT)
            put(R.id.info_people, i.people, dev.icaruslab.marquee.marquee.Ui.MUTED)
            infoShown(true)
            poke()
        }
    }

    /** The Info panel open or shut, and the Info button says which: filled while open, outline while shut */
    private var infoOn = false
    private fun infoShown(on: Boolean) {
        infoOn = on
        if (on && chapterAt != null) infoAside = true // waits for the chapter strip to close
        infoBox.visibility = if (on && chapterAt == null) View.VISIBLE else View.GONE
        activity.findViewById<android.widget.ImageView>(R.id.ctl_info).setImageResource(if (on) R.drawable.ic_info_on else R.drawable.ic_info)
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("info button " + if (on) "on" else "off")
    }

    /** Live TV: how far behind live (the time on the right reads LIVE or -m:ss) */
    var liveBehind: (() -> Long)? = null
    /** Pictures for the timeline while scrubbing (Emby's preview file), when the film has them */
    var thumbs: dev.icaruslab.marquee.marquee.ScrubThumbs? = null
    /** How far this TV is with its own scrub pictures (ScrubMaker), for the stats line */
    var makerProgress: (() -> dev.icaruslab.marquee.marquee.ScrubMaker.Progress)? = null
    /** Why this TV makes no scrub pictures for this film ("Not made: live TV", "Failed: no length"), for the stats line */
    var makerNote: String? = null
    /** The stats' Status when this TV cannot make pictures for the stream's kind yet ("HLS not supported yet") */
    var makerStatus: String? = null
    /** Every seek the controls make goes through here (Fast start: a seek waits for its spot, see PlayerActivity.goTo) */
    var seekTo: (Long) -> Unit = { exo.seekTo(it) }
    /** What the timeline says in place of a picture while there can be none yet ("waiting on end index"); null: nothing */
    var barNote: String? = null
    /** Fast start: whether the film's end index is in ("Waiting", "Ready", "None in file"), for the Connection column; null: no row */
    var endIndex: (() -> String?)? = null
    /** The film's chapters as its file names them (FileChapters); empty: none, and no Chapters button or strip */
    var chapters: List<dev.icaruslab.marquee.marquee.Chapter> = emptyList()
        set(value) { field = value; chaptersIn() }
    /** The chapter strip is open with this chapter picked; null: closed */
    private var chapterAt: Int? = null
    private val chapterButton: View = activity.findViewById(R.id.ctl_chapters)
    private val chapterStrip: View = activity.findViewById(R.id.chapter_strip)
    private val chapterCards: android.widget.LinearLayout = activity.findViewById(R.id.chapter_cards)
    private val chapterCount: TextView = activity.findViewById(R.id.chapter_count)
    private val scrubChapter: TextView = activity.findViewById(R.id.scrub_chapter)
    private val controlsRow: View = activity.findViewById(R.id.controls_row)
    /** True while the timeline is being moved (a spot chosen, not yet played) */
    val scrubbing get() = scrubTo != null
    /** Called when the timeline starts being moved */
    var onScrub: (() -> Unit)? = null
    // the card above the timeline while scrubbing: the picture at the head's time (just the time when there's no picture)
    private val scrubLane: View = activity.findViewById(R.id.scrub_lane)
    private val scrubCard: View = activity.findViewById(R.id.scrub_card)
    private val scrubPic: android.widget.ImageView = activity.findViewById(R.id.scrub_pic)
    private val scrubTime: TextView = activity.findViewById(R.id.scrub_time)
    private var opener: View? = null
    private var lastFocus: View = play
    private var statsPanel: StatsPanel? = null
    // what the stats panel reports that the player only tells as it happens
    private var videoDecoder = ""
    private var audioDecoder = ""
    private var audioOut = ""
    private var bandwidth = 0L
    // the app's real download speed, from Android's count of bytes this app received (idle time included),
    // so a line slower than the stream shows as it is
    private val rxTimes = ArrayDeque<Long>()
    private val rxBytes = ArrayDeque<Long>()
    private var rxPeak = 0L
    /** Live TV: delivery, gaps and the last 30 s, for Stats > Connection (LiveLink) */
    private val link = LiveLink()
    private var linkTicks = 0
    private fun sampleRx() {
        val b = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()).takeIf { it >= 0 } ?: return
        if (liveBehind != null) {
            link.tick(b)
            // debug builds: the Connection column's numbers every 5 s, for the emulator checks (no address)
            if (++linkTicks % 5 == 0 && LogFile.debugLogging) Timber.tag("MarqueeLive").d(
                "link ${linkStatus()}, cushion ${LiveCushion.behindMs(exo) ?: -1} ms, gap ${link.longestGapS()} s, delivery ${link.median() ?: -1f} worst ${link.worst() ?: -1f}, needs ${needsBits() ?: -1}")
        }
        val t = android.os.SystemClock.elapsedRealtime()
        rxTimes.addLast(t); rxBytes.addLast(b)
        while (rxTimes.size > 2 && t - rxTimes.first() > 10_000) { rxTimes.removeFirst(); rxBytes.removeFirst() }
        rateOver(2_000)?.let { if (it > rxPeak) rxPeak = it }
    }
    /** Scrub pictures made so far, sampled each second while making runs (the last 10 s), and when it was first seen running */
    private val picTimes = ArrayDeque<Long>()
    private val picDone = ArrayDeque<Int>()
    private var picSince = -1L
    private fun samplePictures() {
        val p = makerProgress?.invoke()
        if (p == null || p.final || p.total <= 0) { picTimes.clear(); picDone.clear(); picSince = -1L; return }
        val t = android.os.SystemClock.elapsedRealtime()
        if (picSince < 0) picSince = t
        picTimes.addLast(t); picDone.addLast(p.done)
        while (picTimes.size > 2 && t - picTimes.first() > 10_000) { picTimes.removeFirst(); picDone.removeFirst() }
    }

    /**
     * Stats' "Time left" while the scrub pictures are still being made: the spots left at the pace of the last 10 s
     * ("~40s", "~3 min"). Shown once making has run 10 s (a pace from less is a guess); "Waiting for playback" while
     * making waits for the buffer; null when they are all made or no pace is known.
     */
    private fun picturesLeft(p: dev.icaruslab.marquee.marquee.ScrubMaker.Progress): String? {
        if (p.final || p.total <= 0) return null
        if (p.waiting) return "Waiting for playback"
        if (picSince < 0 || picTimes.size < 2 || picTimes.last() - picSince < 10_000) return null
        val made = picDone.last() - picDone.first()
        val ms = picTimes.last() - picTimes.first()
        val left = p.total - p.done
        if (made <= 0 || ms <= 0 || left <= 0) return null
        val s = left.toLong() * ms / made / 1000
        return "~" + if (s < 60) "${maxOf(5L, (s + 4) / 5 * 5)}s" else "${(s + 30) / 60} min"
    }

    /** Bits a second received over the last [ms], or null before there's that much */
    private fun rateOver(ms: Long): Long? {
        if (rxTimes.size < 2) return null
        val t = rxTimes.last(); val b = rxBytes.last()
        var i = rxTimes.size - 1
        while (i > 0 && t - rxTimes[i] < ms) i--
        val span = t - rxTimes[i]
        return if (span < ms / 2) null else (b - rxBytes[i]) * 8 * 1000 / span
    }
    private var stalls = 0
    private var wasReady = false
    private val opened = android.os.SystemClock.elapsedRealtime()
    private var firstFrameMs = -1L

    // counts all the time, not only while the stats are up, so "Fastest seen" covers the whole film
    private val rxTick = object : Runnable {
        override fun run() {
            if (activity.isDestroyed) return
            sampleRx()
            sampleBufferRate()
            samplePictures()
            ticker.postDelayed(this, 1_000)
        }
    }

    // Bytes the buffer holds per second of video (video + audio), a running average (about the last 30 s)
    // so the target below settles instead of jumping with each scene's bitrate
    private var bufferBytesPerSec = 0f
    private fun sampleBufferRate() {
        val ahead = exo.totalBufferedDuration / 1000f
        val used = StreamBuffer.usedBytes()
        if (ahead < 2f || used <= 0) return
        val now = used / ahead
        bufferBytesPerSec = if (bufferBytesPerSec == 0f) now else bufferBytesPerSec + (now - bufferBytesPerSec) / 30f
    }

    /** Going away by themselves after HIDE_AFTER_MS without a key, unless a menu is open */
    private val hide = Runnable {
        // (a spot chosen but not yet jumped to stays on screen until OK or Back)
        if (panelOpen || scrubTo != null || chapterAt != null) return@Runnable
        hiddenAt = android.os.SystemClock.uptimeMillis()
        hide()
    }
    /** Twice a second while up: the times, the timeline and the stats follow playback */
    private val tick: Runnable = Runnable { paint(); ticker.postDelayed(tick, PAINT_EVERY_MS) }

    /** The controls on or off screen, with what comes with them: the clock, the subtitles moved up, the repaint */
    private fun chrome(up: Boolean) {
        root.visibility = if (up) View.VISIBLE else View.INVISIBLE
        clock?.visibility = if (up) View.VISIBLE else View.GONE
        playerView.subtitleView?.translationY = if (up) -dp(SUBTITLE_LIFT_DP).toFloat() else 0f
        ticker.removeCallbacks(tick)
        if (up) ticker.post(tick)
    }

    private val buttons = listOf(R.id.ctl_play, R.id.ctl_restart, R.id.ctl_next, R.id.ctl_info, R.id.ctl_chapters, R.id.ctl_stats, R.id.ctl_subtitles, R.id.ctl_settings, R.id.ctl_sources, R.id.ctl_external)
        .map { activity.findViewById<View>(it) }

    override val visible get() = root.visibility == View.VISIBLE && !jumpOnly

    // ---- a jump waiting for its spot: on the timeline, not a banner ----
    private val jumpLabel: TextView = activity.findViewById(R.id.jump_label)
    private var jumpTo: Long? = null
    /** The controls are "hidden" but the timeline stays, same size and place, while a jump waits */
    private var jumpOnly = false
    /** Everything but the timeline (and its fade): faded out while only the timeline stays */
    private val chrome by lazy {
        listOfNotNull((root as? ViewGroup)?.getChildAt(0), activity.findViewById(R.id.ctl_back), activity.findViewById(R.id.top_title),
            activity.findViewById(R.id.controls_row), infoBox)
    }

    private fun jumpOnly(on: Boolean) {
        if (jumpOnly == on) return
        jumpOnly = on
        chrome.forEach { it.alpha = if (on) 0f else 1f }
        if (on) { root.visibility = View.VISIBLE; ticker.removeCallbacks(tick); ticker.post(tick) }
    }

    override fun jump(to: Long?) {
        jumpTo = to
        if (to == null && jumpOnly) { jumpOnly(false); root.visibility = View.INVISIBLE; ticker.removeCallbacks(tick) }
        else if (to != null && root.visibility != View.VISIBLE) jumpOnly(true)
        paint()
    }
    override val panelOpen get() = side.isOpen || statsPanel != null

    init {
        exo.addAnalyticsListener(link.listener)
        exo.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { videoDecoder = decoderName }
            override fun onAudioDecoderInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { audioDecoder = decoderName }
            override fun onAudioTrackInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) {
                val enc = when (audioTrackConfig.encoding) {
                    C.ENCODING_AC3 -> "Dolby Digital (passthrough)"
                    C.ENCODING_E_AC3 -> "Dolby Digital+ (passthrough)"
                    C.ENCODING_E_AC3_JOC -> "Dolby Digital+ Atmos (passthrough)"
                    C.ENCODING_DTS -> "DTS (passthrough)"
                    C.ENCODING_DTS_HD -> "DTS-HD (passthrough)"
                    C.ENCODING_DOLBY_TRUEHD -> "TrueHD (passthrough)"
                    C.ENCODING_PCM_16BIT -> "PCM 16-bit (decoded)"
                    C.ENCODING_PCM_FLOAT -> "PCM float (decoded)"
                    else -> "encoding ${audioTrackConfig.encoding}"
                }
                val ch = Integer.bitCount(audioTrackConfig.channelConfig)
                audioOut = "$enc · ${channelName(ch)} · ${audioTrackConfig.sampleRate / 1000} kHz" + (if (audioTrackConfig.tunneling) " · tunneled" else "")
            }
            override fun onBandwidthEstimate(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) { bandwidth = bitrateEstimate }
            override fun onRenderedFirstFrame(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (firstFrameMs < 0) firstFrameMs = android.os.SystemClock.elapsedRealtime() - opened
            }
            override fun onPlaybackStateChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, state: Int) {
                if (state == androidx.media3.common.Player.STATE_READY) wasReady = true
                else if (state == androidx.media3.common.Player.STATE_BUFFERING && wasReady) stalls++
            }
        })
        line.accent = accent
        // scrub card: square corners with a 2 dp edge around the picture; the time on a surface chip
        scrubPic.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(dev.icaruslab.marquee.marquee.Ui.BG); setStroke(dp(2), dev.icaruslab.marquee.marquee.Ui.TEXT)
        }
        scrubPic.clipToOutline = true
        // (the picture stays inside the 2 dp edge; without this, centerCrop paints over the edge)
        scrubPic.cropToPadding = true
        scrubPic.elevation = dp(8).toFloat()
        // the picture's shadow may fall outside the card and the lane
        (scrubCard as ViewGroup).clipChildren = false
        (scrubLane as ViewGroup).clipChildren = false
        scrubTime.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(999).toFloat(); setColor(dev.icaruslab.marquee.marquee.Ui.SURFACE)
        }
        scrubTime.setTextColor(dev.icaruslab.marquee.marquee.Ui.TEXT)
        scrubTime.typeface = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.space_grotesk_bold) ?: android.graphics.Typeface.DEFAULT_BOLD
        ticker.post(rxTick)
        click(R.id.ctl_back) { leave(false) }
        click(R.id.ctl_play) { exo.playWhenReady = !exo.playWhenReady; paint() }
        click(R.id.ctl_restart) { seekTo(0L); exo.play(); paint() }
        click(R.id.ctl_next) { leave(true) }
        click(R.id.ctl_live) { leave(true) }
        click(R.id.ctl_info) { toggleInfo() }
        click(R.id.ctl_chapters) { line.isFocusable = true; line.requestFocus(); openChapters() }
        scrubChapter.setTextColor(dev.icaruslab.marquee.marquee.Ui.TEXT)
        chapterCount.setTextColor(dev.icaruslab.marquee.marquee.Ui.MUTED)
        activity.findViewById<View>(R.id.ctl_next).visibility = if (hasNext) View.VISIBLE else View.GONE
        click(R.id.ctl_stats) { showStats(it) }
        click(R.id.ctl_subtitles) { showSubtitles(it) }
        click(R.id.ctl_settings) { showSettings(it) }
        // Sources: the controls go away (as with the stats) and the title page's Sources panel opens over the video
        click(R.id.ctl_sources) { hide(); activity.openSources() }
        click(R.id.ctl_external) { showPlayers(it) }
        // Left/Right on the timeline: a press moves the smallest step chosen in Settings > Playback > Scrub steps
        // (default 5 s and 30 s); held, it moves up to the next step every 1.5 s. Only the head and its picture move, and
        // the video plays on where it was: OK jumps there (and hides the controls), Back drops the spot (cancelScrub)
        line.setOnKeyListener { _, code, event ->
            if (chapterKey(code, event)) return@setOnKeyListener true
            val direction = when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT -> +1
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (scrubTo == null) return@setOnKeyListener false
                    // OK commits the seek and plays on, even when the scrub started from pause; the controls go away
                    if (event.action == KeyEvent.ACTION_UP) { commitScrub(); exo.play(); hide() }
                    return@setOnKeyListener true
                }
                else -> return@setOnKeyListener false
            }
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    val held = event.eventTime - event.downTime
                    val steps = Prefs.scrubSteps
                    val step = steps[(held / 1_500).toInt().coerceAtMost(steps.size - 1)] * 1_000L
                    val duration = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }
                    var target = ((scrubTo ?: exo.currentPosition) + direction * step).coerceAtLeast(0L)
                    if (duration != null) target = target.coerceAtMost((duration - 1_000L).coerceAtLeast(0L))
                    if (scrubTo == null) { onScrub?.invoke(); scrubView(true) }
                    scrubTo = target
                    Timber.tag("MarqueeScrub").d("head $target")
                }
            }
            paint()
            poke()
            true
        }
    }

    /** The buttons' size: 40 dp on a TV, less on a narrow screen */
    override fun fit(widthDp: Int) {
        val count = buttons.count { it.visibility != View.GONE }.coerceAtLeast(1)
        val edge = dp(minOf(40, widthDp / count - 4))
        val pad = edge / 4
        for (b in buttons) {
            val lp = b.layoutParams as ViewGroup.MarginLayoutParams
            lp.width = edge; lp.height = edge; lp.marginEnd = dp(4)
            b.layoutParams = lp
            b.setPadding(pad, pad, pad, pad)
        }
    }

    /** A bar button: [action] on OK; while it has the remote its name shows under the title */
    private fun click(id: Int, action: (View) -> Unit) {
        val button = activity.findViewById<View>(id)
        val hint = activity.findViewById<TextView>(R.id.ctl_hint)
        button.setOnClickListener(action)
        button.setOnFocusChangeListener { v, focused ->
            if (!focused) { if (hint?.tag != "plain") hint?.visibility = View.INVISIBLE; return@setOnFocusChangeListener }
            lastFocus = v
            if (LogFile.debugLogging) Timber.tag("MarqueePane").d("button ${v.contentDescription}")
            val name = v.contentDescription?.toString().orEmpty()
            if (hint != null && hint.tag != "plain") { hint.text = name; hint.visibility = if (name.isEmpty()) View.INVISIBLE else View.VISIBLE }
        }
    }

    /** Where the timeline is being moved to (the video jumps there on OK, see [commitScrub]) */
    private var scrubTo: Long? = null

    /** The one seek of a scrub: the video goes to the head's spot and buffers only now, not on every press */
    private fun commitScrub() {
        val to = scrubTo ?: return
        scrubTo = null
        scrubView(false)
        Timber.tag("MarqueeScrub").i("seek $to")
        // debug builds: where the scrub aimed and where the player is 3 s later (tools/screens/tests/live-any.sh G3)
        if (LogFile.debugLogging) {
            Timber.tag("MarqueeSeek").d("skip from ${exo.currentPosition} to $to ms")
            ticker.postDelayed({ Timber.tag("MarqueeSeek").d("position ${exo.currentPosition} ms") }, 3_000)
        }
        seekTo(to)
        cardUntil = android.os.SystemClock.uptimeMillis() + CARD_LINGER_MS
    }

    override fun cancelScrub(): Boolean {
        if (chapterAt != null) { closeChapters(); Timber.tag("MarqueeChapters").i("strip closed by Back, stays at ${exo.currentPosition}"); poke(); return true }
        val was = scrubTo ?: return false
        scrubTo = null
        cardUntil = 0L
        scrubView(false)
        Timber.tag("MarqueeScrub").i("cancel, stays at ${exo.currentPosition} (head was $was)")
        paint()
        poke()
        return true
    }

    /** While the timeline is being moved only the timeline and its picture stay; the rest fades out and comes back after */
    private fun scrubView(on: Boolean) {
        if (jumpOnly) return
        (chrome + listOfNotNull(clock)).forEach { it.animate().alpha(if (on) 0f else 1f).setDuration(150).start() }
    }

    private var lastPicture: android.graphics.Bitmap? = null

    /** The scrub card stays up a moment after the key is let go, so a single tap shows its picture too */
    private var cardUntil = 0L

    override fun scrub() {
        show()
        line.isFocusable = true
        line.requestFocus()
    }

    override fun showInfo() {
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("controls with info")
        show()
        if (infoBox.visibility != View.VISIBLE) toggleInfo()
        // debug: what the screen shows 1 s on, for the emulator test (tools/screens/tests/live-redesign.sh)
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) ticker.postDelayed({
            fun shown(id: Int) = activity.findViewById<View>(id)?.let { it.isShown } == true
            fun text(id: Int) = activity.findViewById<TextView>(id)?.takeIf { it.isShown }?.text?.toString().orEmpty()
            val ten = listOf("ctl_rewind", "ctl_forward").count { activity.resources.getIdentifier(it, "id", activity.packageName) != 0 }
            Timber.tag("MarqueeLive").i("controls 1 s on: visible $visible, play ${play.width}px, live ${shown(R.id.ctl_live)}, ten-second buttons $ten, " +
                "info title '${text(R.id.info_title)}' line '${infoMeta.view.takeIf { it.isShown }?.let { "${lastInfo?.parts?.filter { p -> p.isNotBlank() }} + ${lastInfo?.genres}" }.orEmpty()}' desc '${text(R.id.info_desc)}', info button ${if (infoOn) "on" else "off"}")
        }, 1000)
    }

    override fun show() {
        if (jumpOnly) { jumpOnly(false); chrome(false) }
        val wasUp = visible
        if (!wasUp) {
            chrome(true)
            // back to the button last used, while it's still there
            (lastFocus.takeIf { it.isShown } ?: play).requestFocus()
            // Info comes back open when it was left open on this TV
            if (Prefs.on(INFO_KEY, false) && infoBox.visibility != View.VISIBLE) toggleInfo()
        }
        poke()
    }

    override fun poke() { ticker.removeCallbacks(hide); ticker.postDelayed(hide, HIDE_AFTER_MS) }

    override var hiddenAt = 0L
        private set

    override fun hide() {
        if (LogFile.debugLogging && visible) Timber.tag("MarqueeLive").d("controls hidden by " + Throwable().stackTrace.drop(1).take(3).joinToString(" < ") { it.methodName + ":" + it.lineNumber })
        // a spot chosen but not jumped to (no OK) is dropped: the video stays where it is
        if (chapterAt != null) closeChapters()
        if (scrubTo != null) { scrubTo = null; cardUntil = 0L; (chrome + listOfNotNull(clock)).forEach { it.animate().cancel(); it.alpha = 1f } }
        closePanel()
        infoShown(false)
        // INVISIBLE, not GONE: the controls stay laid out, so the first Left/Right after a video opens reaches the
        // timeline (a key only goes to a focused view that has bounds; before, it fell to the full-screen player view)
        chrome(false)
        ticker.removeCallbacks(hide)
        playerView.requestFocus()
        // a jump still waiting: the timeline stays where it was
        if (jumpTo != null) jumpOnly(true)
    }

    override fun release() = ticker.removeCallbacksAndMessages(null)

    // ---- chapters: a strip of every chapter over the timeline; the rest of the controls stay where they are ----
    /** The length the chapter gaps were drawn for (they are drawn again once the length is known or changes) */
    private var markedFor = -1L

    /** The chapter playing at [ms]; -1 when the film has none */
    private fun chapterOf(ms: Long): Int = chapters.indexOfLast { it.startMs <= ms }.let { if (it < 0 && chapters.isNotEmpty()) 0 else it }

    private fun chapterLabel(i: Int) = chapters[i].name.ifEmpty { "Chapter ${i + 1}" }.let { "${i + 1} · $it" }

    /** The chapters came in: the button shows, the timeline gets its gaps and the strip its cards */
    private fun chaptersIn() {
        markedFor = -1L
        chapterButton.visibility = if (chapters.isNotEmpty()) View.VISIBLE else View.GONE
        chapterCards.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        for ((i, c) in chapters.withIndex()) {
            val card = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
            val pic = android.widget.ImageView(activity).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(dev.icaruslab.marquee.marquee.Ui.SURFACE_2) }
                clipToOutline = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            card.addView(pic, android.widget.LinearLayout.LayoutParams(dp(CARD_W), dp(CARD_W * 9 / 16)))
            card.addView(TextView(activity).apply { text = chapterLabel(i); textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(dev.icaruslab.marquee.marquee.Ui.TEXT); setPadding(0, dp(6), 0, 0) },
                android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            card.addView(TextView(activity).apply { text = time(c.startMs); textSize = 13f; setTextColor(dev.icaruslab.marquee.marquee.Ui.MUTED); fontFeatureSettings = "tnum" })
            chapterCards.addView(card, android.widget.LinearLayout.LayoutParams(dp(CARD_W), android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(CARD_GAP) })
        }
        Timber.tag("MarqueeChapters").i("${chapters.size} chapters on the timeline")
        paint()
    }

    /** Keys while the remote is on the timeline: Up opens the strip; with it open, Left/Right pick, OK jumps, Down closes it */
    private fun chapterKey(code: Int, event: KeyEvent): Boolean {
        val at = chapterAt
        if (at == null) {
            // while a spot is chosen the buttons are faded out, so Up and Down never leave the timeline: Up opens the
            // chapter strip on the spot's chapter, Down stays (OK jumps, Back cancels)
            if (scrubTo != null && code == KeyEvent.KEYCODE_DPAD_DOWN) return true
            if (scrubTo != null && code == KeyEvent.KEYCODE_DPAD_UP && chapters.isEmpty()) return true
            if (code != KeyEvent.KEYCODE_DPAD_UP || chapters.isEmpty()) return false
            if (event.action == KeyEvent.ACTION_DOWN) openChapters()
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (event.action == KeyEvent.ACTION_DOWN) {
                chapterAt = (at + if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1).coerceIn(0, chapters.size - 1)
                Timber.tag("MarqueeChapters").d("picked ${chapterAt!! + 1} at ${chapters[chapterAt!!].startMs}")
                paint(); poke()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (event.action == KeyEvent.ACTION_UP) {
                val c = chapters[at]
                Timber.tag("MarqueeChapters").i("jump to chapter ${at + 1} at ${c.startMs}")
                closeChapters()
                seekTo(c.startMs)
                exo.play()
                hide()
            }
            // Down closes the strip: back to the buttons, or, opened mid-scrub, back to scrubbing at the same spot
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (event.action == KeyEvent.ACTION_DOWN) { closeChapters(); poke() }; return scrubTo != null }
            KeyEvent.KEYCODE_DPAD_UP -> {}
            else -> return false
        }
        return true
    }

    /** The Info box was open when the chapter strip opened */
    private var infoAside = false

    private fun openChapters() {
        if (chapters.isEmpty()) return
        // opened mid-scrub: on the chapter under the scrub spot, which stays chosen behind the strip
        val from = scrubTo ?: exo.currentPosition
        chapterAt = chapterOf(from)
        Timber.tag("MarqueeChapters").i("strip open on chapter ${chapterAt!! + 1}, playing at ${exo.currentPosition}" + (scrubTo?.let { ", scrub spot $it" } ?: ""))
        chapterStrip.visibility = View.VISIBLE
        // the Info box steps aside while choosing a chapter, and comes back after
        infoAside = infoBox.visibility == View.VISIBLE
        if (infoAside) infoBox.visibility = View.GONE
        // (mid-scrub the buttons stay faded out)
        if (scrubTo == null) controlsRow.animate().alpha(0.55f).setDuration(150).start()
        paint(); poke()
    }

    private fun closeChapters() {
        if (chapterAt == null) return
        chapterAt = null
        chapterStrip.visibility = View.GONE
        if (infoAside && infoOn) infoBox.visibility = View.VISIBLE
        infoAside = false
        line.picked = null
        if (scrubTo == null) { controlsRow.animate().cancel(); controlsRow.alpha = 1f }
        paint()
    }

    /** The strip: the picked card bigger and framed, held third from the left while the others slide past */
    private fun paintChapters() {
        val pick = chapterAt ?: return
        val playing = chapterOf(exo.currentPosition)
        chapterCount.text = "Chapter ${pick + 1} of ${chapters.size}"
        for (i in 0 until chapterCards.childCount) {
            val card = chapterCards.getChildAt(i) as android.widget.LinearLayout
            val pic = card.getChildAt(0) as android.widget.ImageView
            val big = i == pick
            val w = dp(if (big) CARD_BIG else CARD_W)
            (card.layoutParams as android.widget.LinearLayout.LayoutParams).let { if (it.width != w) { it.width = w; card.layoutParams = it } }
            (pic.layoutParams).let { if (it.width != w) { it.width = w; it.height = w * 9 / 16; pic.layoutParams = it } }
            pic.foreground = if (big) android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setStroke(dp(3), dev.icaruslab.marquee.marquee.Ui.TEXT) } else null
            card.alpha = if (big) 1f else 0.7f
            (card.getChildAt(2) as TextView).let { t ->
                t.setTextColor(if (i == playing) dev.icaruslab.marquee.marquee.Ui.ACCENT else dev.icaruslab.marquee.marquee.Ui.MUTED)
                t.text = time(chapters[i].startMs) + if (i == playing) " · PLAYING" else ""
            }
            // the chapter's best scrub picture, not its first frame (often a fade); OK still jumps to the start
            val end = chapters.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE
            thumbs?.best(chapters[i].startMs, end) { paint() }?.let { b -> if ((pic.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap !== b) pic.setImageBitmap(b) }
        }
        val step = dp(CARD_W + CARD_GAP)
        val most = (chapters.size * step + dp(CARD_BIG - CARD_W) - chapterStrip.width).coerceAtLeast(0)
        val x = -(maxOf(0, pick - 2) * step).coerceAtMost(most).toFloat()
        if (chapterCards.translationX != x) chapterCards.animate().translationX(x).setDuration(180).start()
    }

    fun paint() {
        play.setImageResource(if (exo.playWhenReady) R.drawable.ic_player_pause else R.drawable.ic_player_play)
        val duration = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val at = scrubTo ?: exo.currentPosition
        timeNow.text = time(at)
        val pick = chapterAt
        if (pick != null) timeNow.text = "${time(exo.currentPosition)} → ${time(chapters[pick].startMs)}"
        if (duration > 0 && chapters.isNotEmpty() && markedFor != duration) { markedFor = duration; line.marks = FloatArray(chapters.size) { chapters[it].startMs.toFloat() / duration } }
        line.picked = if (pick != null && duration > 0) chapters[pick].startMs.toFloat() / duration to ((chapters.getOrNull(pick + 1)?.startMs ?: duration).toFloat() / duration) else null
        val behind = liveBehind?.invoke()
        timeLeft.text = if (behind != null) (if (behind < 15_000L) "LIVE" else "-" + time(behind)) else if (duration > 0) time(duration) else "--:--"
        line.played = if (duration > 0) at.toFloat() / duration else 0f
        line.loaded = if (duration > 0) exo.bufferedPosition.toFloat() / duration else 0f
        line.playing = if (scrubTo != null && duration > 0) exo.currentPosition.toFloat() / duration else -1f
        paintScrubCard(at, duration)
        if (pick != null) paintChapters()
        paintJump(duration)
        statsPanel?.show(statsColumns())
    }

    /** "Loading 1:12:04…" over the jump's diamond, kept inside the timeline's row */
    private fun paintJump(duration: Long) {
        val to = jumpTo
        line.target = if (to != null && duration > 0) to.toFloat() / duration else -1f
        if (to == null || duration <= 0 || scrubTo != null) { jumpLabel.visibility = View.GONE; return }
        jumpLabel.text = "Loading ${time(to)}…"
        jumpLabel.visibility = View.VISIBLE
        jumpLabel.post {
            val row = line.parent as? View ?: return@post
            val x = line.left + line.width * line.target - jumpLabel.width / 2f
            jumpLabel.translationX = x.coerceIn(0f, (row.width - jumpLabel.width).coerceAtLeast(0).toFloat())
        }
    }

    /**
     * While the timeline is being moved: a card over the head with the picture at that time (when the film has
     * pictures) and the time under it. It follows the head and stays inside the screen edges.
     */
    private fun paintScrubCard(at: Long, duration: Long) {
        val lingering = android.os.SystemClock.uptimeMillis() < cardUntil
        // the chapter strip, opened mid-scrub, takes the card's place until it closes
        if ((scrubTo == null && !lingering) || chapterAt != null || duration <= 0 || liveBehind != null) {
            if (scrubLane.visibility != View.GONE) { scrubLane.visibility = View.GONE; scrubPic.setImageDrawable(null) }
            return
        }
        // decoded off the main thread: the card repaints once the picture is in
        val picture = thumbs?.at(at) { if (scrubTo != null || android.os.SystemClock.uptimeMillis() < cardUntil) paint() }
        // (one line each time the card's picture changes, so a test can see it follow the head)
        if (picture != null && picture !== lastPicture) Timber.tag("MarqueeScrub").d("picture at $at")
        lastPicture = picture
        scrubPic.setImageBitmap(picture)
        scrubPic.visibility = if (picture != null) View.VISIBLE else View.GONE
        if (picture != null) fitScrubPic(picture.width, picture.height)
        // the picture says where you are (the clock sits under the timeline); the time only stands in for a missing picture
        scrubTime.visibility = if (picture != null) View.GONE else View.VISIBLE
        scrubTime.text = barNote?.let { "${time(at)}\n$it" } ?: time(at)
        val ci = chapterOf(at)
        scrubChapter.visibility = if (ci >= 0) View.VISIBLE else View.GONE
        if (ci >= 0) scrubChapter.text = chapterLabel(ci)
        scrubLane.visibility = View.VISIBLE
        // (the timeline's row is laid out even before the lane, so its sizes are always there)
        val row = line.parent as View
        val cardW = dp(320)
        val headX = line.left + line.width * (at.toFloat() / duration)
        scrubCard.translationX = (headX - cardW / 2f).coerceIn(0f, (row.width - cardW).coerceAtLeast(0).toFloat())
    }

    /**
     * The scrub picture keeps the film's own shape: at most 316 x 176 dp inside its 2 dp edge, a wide film gets a
     * shorter box (a narrow one a slimmer box), never a stretch or a crop. Every picture of a film is the same size,
     * so the box is set once and stays put while scrubbing.
     */
    private fun fitScrubPic(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val fit = minOf(dp(316).toFloat() / w, dp(176).toFloat() / h)
        val lp = scrubPic.layoutParams
        val bw = Math.round(w * fit) + dp(4)
        val bh = Math.round(h * fit) + dp(4)
        if (lp.width != bw || lp.height != bh) { lp.width = bw; lp.height = bh; scrubPic.layoutParams = lp }
    }

    /**
     * Stats > Picture > Thumbnail Scrubbing. Status is what scrubbing can use now: "Not available" (no frame yet),
     * "Partial" (some), "Active" (every frame ready). While making runs, one row per pass, every row in one format,
     * "done / total · %" (the 1 min pass counts the one-a-minute spots, the fine pass only the rest), then "Time left"
     * at the pace of the last 10 s, or "Waiting for playback" while making waits for the buffer. Once every frame is
     * ready it is one line, "Active · made / spots" (a spot that could not be made is the gap between the two).
     */
    fun scrubbingRows(): Pair<String, List<Pair<String, String>>> {
        val p = makerProgress?.invoke()
        val shown = thumbs?.count ?: 0
        val total = p?.total?.takeIf { it > 0 }
        // in software only the minute spots count, whatever else a server held
        val have = if (p?.software != null) p.done else maxOf(p?.done ?: 0, shown)
        // (two short rows: the column cuts a long value off)
        val software = p?.software?.let { listOf("Software" to "1 per minute", "Why" to it) }.orEmpty()
        // every frame ready: the maker finished, or a whole set came from the server or the library with no maker at work
        val complete = shown > 0 && (p?.final == true || (total != null && have >= total) || (makerProgress == null && makerNote == null))
        if (complete) {
            val skipped = (p?.skippedMinutes ?: 0) + (p?.skippedFine ?: 0)
            val spots = total ?: shown
            return "Active · ${spots - skipped} / $spots" to software
        }
        makerStatus?.let { return it to emptyList() }
        val status = if (have == 0) "Not available" else "Partial"
        fun count(done: Int, of: Int) = "$done / $of · ${if (of > 0) (done * 100 / of).coerceIn(0, 100) else 0}%"
        val left = p?.let { picturesLeft(it) }?.let { listOf("Time left" to it) } ?: emptyList()
        val rows: List<Pair<String, String>> = when {
            makerNote != null -> listOf("Progress" to makerNote!!)
            p != null && total != null && p.minutes > 0 -> {
                val rest = total - p.minutes
                listOfNotNull("1 min pass" to count(p.minutesDone, p.minutes),
                    ("${p.stepS} s pass" to count((p.done - p.minutesDone).coerceIn(0, rest), rest)).takeIf { p.software == null }) + left
            }
            p != null && total != null -> listOf("Done" to count(have, total)) + left
            p != null && p.reading -> listOf("Progress" to "Reading the film's index")
            // before the film's length is known: the same shape, with no count yet
            p != null && !p.final -> listOf("Done" to "0 · 0%") + left
            else -> emptyList()
        }
        return status to rows + software
    }

    /** The rows on one log line */
    fun scrubbingLine() = scrubbingRows().let { (status, rows) -> status + rows.joinToString("") { " | ${it.first}: ${it.second}" } }

    /** 1:05 or 1:02:05 */
    private fun time(ms: Long): String {
        val sec = ms.coerceAtLeast(0) / 1000
        val clock = "%02d:%02d".format(sec / 60 % 60, sec % 60)
        return if (sec >= 3600) "${sec / 3600}:$clock" else clock.removePrefix("0")
    }

    /** The remote inside an open menu (the stats take it too: OK shows or hides the raw details) */
    override fun panelKey(code: Int): Boolean {
        val stats = statsPanel
        if (stats != null) {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) { stats.toggleDetails(); paint(); return true }
            return code in ARROWS
        }
        return side.key(code)
    }

    /** Back: the stats close; a menu steps out one level (the gear's menus go back to the gear menu) */
    override fun closePanel(): Boolean {
        val stats = statsPanel
        if (stats != null) {
            stats.remove(); statsPanel = null
            ticker.removeCallbacks(tick) // (show() starts it again)
            show(); opener?.requestFocus(); poke()
            return true
        }
        return side.back()
    }

    // ---- the gear: one menu for sound, subtitle look, speed and picture ----

    private fun speedName(speed: Float) = if (speed == 1f) "Normal" else "${speed}x"
    private fun audioNow(): String = exo.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }?.let { g ->
        (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { trackName(g.getTrackFormat(it), C.TRACK_TYPE_AUDIO, 1) }
    } ?: "Off"
    private fun subtitleTiming(ms: Long) = if (ms == 0L) "In sync" else "%+.2f s".format(ms / 1000f)
    private fun pictureNow() = (FITS.firstOrNull { it.second == playerView.resizeMode }?.first ?: "Fit") +
        (zooms().firstOrNull { it.first == zoom.mode && it.first != "off" }?.let { " · ${it.second}" } ?: "")
    private fun zooms() = listOfNotNull("off" to "Off", ("auto" to "Remove black bars").takeIf { zoom.canMeasure }, "1.1" to "110%", "1.25" to "125%", "1.33" to "133%")

    private fun showSettings(from: View) = side.open(from, "Settings") {
        row("Audio", value = audioNow()) { side.push("Audio") { audioMenu() } }
        row("Speed", value = speedName(exo.playbackParameters.speed)) { side.push("Speed") { speedMenu() } }
        row("Picture", value = pictureNow()) { side.push("Picture") { pictureMenu() } }
        if (rebuildThumbs != null) row("Rebuild thumbnails", then = SidePanel.Then.CLOSE) { rebuildThumbs?.invoke() }
    }

    /** Settings > Rebuild thumbnails: drops this film's scrub pictures and makes them again (null: this film cannot) */
    var rebuildThumbs: (() -> Unit)? = null

    private fun SidePanel.speedMenu() {
        for (speed in SPEEDS) row(speedName(speed), exo.playbackParameters.speed == speed, SidePanel.Then.MARK) { exo.setPlaybackSpeed(speed) }
    }

    private fun SidePanel.pictureMenu() {
        section("Shape")
        for ((name, mode) in FITS) row(name, playerView.resizeMode == mode, SidePanel.Then.MARK) { playerView.resizeMode = mode }
        section("Zoom")
        for ((value, name) in zooms()) row(name, zoom.mode == value, SidePanel.Then.STAY) { zoom.set(value); redraw() }
    }

    private fun SidePanel.audioMenu() {
        trackRows(C.TRACK_TYPE_AUDIO)
        section("Offset")
        val say = { ms: Long -> heading(if (ms == 0L) "Audio" else "Audio · ${subtitleTiming(ms)}") }
        say(audioDelay(0))
        row("Play sound 0.05 s earlier", then = SidePanel.Then.STAY) { say(audioDelay(-50)) }
        row("Play sound 0.05 s later", then = SidePanel.Then.STAY) { say(audioDelay(+50)) }
        section("Sound")
        for (mode in dev.icaruslab.marquee.player.VoiceLift.MODES) row(mode.label, sound.mode === mode, SidePanel.Then.STAY) { sound.mode = mode; redraw() }
    }

    private fun trackName(format: androidx.media3.common.Format, type: Int, number: Int): String {
        val name = activity.trackLabel(format) ?: format.label
            ?: format.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage }?.takeIf { it.isNotEmpty() } ?: "Track $number"
        if (type != C.TRACK_TYPE_AUDIO) return name
        val layout = if (format.channelCount > 0) " · ${channelName(format.channelCount)}" else ""
        return name + layout + audioKind(format.sampleMimeType)
    }

    /** The player's own tracks of [type]; picking one switches at once and the menu stays, to try the next */
    private fun SidePanel.trackRows(type: Int, own: String? = null): Int {
        var number = 0
        for (group in exo.currentTracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                val playable = group.isTrackSupported(i)
                // (a sound track this TV can't play stays listed, so it's clear why there's no sound)
                if (!playable && type != C.TRACK_TYPE_AUDIO) continue
                number++
                val format = group.getTrackFormat(i)
                val name = trackName(format, type, number)
                if (!playable) { row("$name · can't play here", then = SidePanel.Then.STAY) {}; continue }
                row(name, own == null && group.isTrackSelected(i), SidePanel.Then.MARK) {
                    if (type == C.TRACK_TYPE_TEXT) activity.ownSubtitleOff()
                    val choice = TrackSelectionOverride(group.mediaTrackGroup, i)
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setOverrideForType(choice).setTrackTypeDisabled(type, false).build()
                    if (type == C.TRACK_TYPE_AUDIO) AudioMemory.save(activity, activity.sourceKey, format)
                    else activity.subtitlesPicked(true)
                }
            }
        }
        if (number == 0 && type == C.TRACK_TYPE_AUDIO) row("No other audio", then = SidePanel.Then.STAY) {}
        return number
    }

    // ---- Subtitles: its own button ----

    private fun showSubtitles(from: View) = side.open(from, "Subtitles") {
        // a subtitle found later shows over the picture, not as one of the player's tracks
        val own = activity.ownSubtitle()
        val anyOn = own != null || exo.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        row("Off", !anyOn, SidePanel.Then.MARK) {
            activity.ownSubtitleOff()
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            activity.subtitlesPicked(false)
        }
        trackRows(C.TRACK_TYPE_TEXT, own)
        for (sub in activity.addedSubs) {
            row("${dev.icaruslab.marquee.marquee.Play.language(sub.lang).ifEmpty { "Subtitle" }} · ${sub.addon}", sub.url == own, SidePanel.Then.MARK) { activity.useSubtitle(sub) }
        }
        // every subtitle the add-ons offer, by language
        if (activity.canFindSubtitles()) {
            section("More")
            row("Find subtitles…", then = SidePanel.Then.STAY) { findSubtitles(fresh = true) }
        }
        // timing, and dimming on HDR and Dolby Vision (kept for this film or episode): the same menu as the choice
        section("Offset")
        val say = { ms: Long -> heading(if (ms == 0L) "Subtitles" else "Subtitles · ${subtitleTiming(ms)}") }
        say(subtitleDelay(0))
        row("Show 0.25 s earlier", then = SidePanel.Then.STAY) { say(subtitleDelay(-250)) }
        row("Show 0.25 s later", then = SidePanel.Then.STAY) { say(subtitleDelay(+250)) }
        if (activity.hdrVideo) {
            section("Appearance")
            row("Enable dimming", activity.subDimOn(), SidePanel.Then.STAY) {
                val on = !activity.subDimOn()
                activity.setSubDim(on)
                if (LogFile.debugLogging) Timber.tag("MarqueeSubs").d("panel dim ${if (on) "on" else "off"}")
                redraw()
            }.tag = if (activity.subDimOn()) "on" else null
        }
        if (LogFile.debugLogging) Timber.tag("MarqueeSubs").d("panel " + words())
    }

    private var foundSubs: List<PlayerActivity.FoundSub>? = null
    private var subLanguage: String? = null

    /** "Find subtitles": the add-ons' subtitles grouped by language (the languages first, as a filter), then pick one */
    private fun findSubtitles(fresh: Boolean) {
        if (fresh || foundSubs == null) {
            foundSubs = null
            activity.searchSubtitles { found ->
                foundSubs = found
                if (side.isOpen && side.title == FIND) side.redraw()
            }
        }
        if (side.title == FIND) side.redraw() else side.push(FIND) { subtitleSearchRows() }
    }

    private fun SidePanel.subtitleSearchRows() {
        val found = foundSubs
        if (found == null) { row("Searching your subtitle add-ons…", then = SidePanel.Then.STAY) {}; return }
        if (found.isEmpty()) { row("Your subtitle add-ons have none for this video · try again", then = SidePanel.Then.STAY) { findSubtitles(fresh = true) }; return }
        val byLang = found.groupBy { it.lang.lowercase() }
        val order = byLang.keys.sortedWith(compareBy<String>({ PREFERRED.indexOf(it).let { i -> if (i < 0) 99 else i } }, { -byLang.getValue(it).size }))
        val lang = subLanguage?.takeIf { it in byLang } ?: order.first()
        fun named(l: String, empty: String) = dev.icaruslab.marquee.marquee.Play.language(l).ifEmpty { empty }
        section("Language")
        for (l in order) row("${named(l, "Unknown")} · ${byLang.getValue(l).size}", l == lang, SidePanel.Then.STAY) { subLanguage = l; redraw() }
        val chosen = byLang.getValue(lang)
        val playing = exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSelected(it) }.mapNotNull { g.getTrackFormat(it).id } }
        section("${named(lang, "Unknown")} · ${chosen.size} found")
        val own = activity.ownSubtitle()
        chosen.forEachIndexed { n, sub ->
            val notes = listOfNotNull(sub.addon, "matches this file".takeIf { sub.matched }, "loaded".takeIf { sub.loaded }).joinToString(" · ")
            val on = own == sub.url || own == null && activity.subtitleIdOf(sub.url)?.let { id -> playing.any { it == id || it.endsWith(":$id") } } == true
            row("${named(sub.lang, "Subtitle")} ${n + 1} · $notes", on) { activity.useSubtitle(sub) }
        }
    }

    /** The video from where it is now, for another player (VLC and MX Player read "position") */
    private fun elsewhereIntent(): android.content.Intent? {
        val stream = org.json.JSONObject(activity.intent.getStringExtra(PlayerActivity.EXTRA_STREAM) ?: "{}")
        val url = stream.optString("url").ifEmpty { return null }
        return android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(android.net.Uri.parse(url), "video/*")
            .putExtra("title", stream.optString("title"))
            .putExtra("position", exo.currentPosition)
            .putExtra("from_start", false)
    }

    /** The other video players on this TV, to hand the video to */
    private fun showPlayers(from: View) {
        val intent = elsewhereIntent() ?: return
        val pm = activity.packageManager
        val apps = pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != activity.packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
        side.open(from, "Play in another player") {
            if (apps.isEmpty()) row("No other video player is installed") {}
            for (app in apps) row(app.loadLabel(pm).toString()) {
                exo.playWhenReady = false
                paint()
                val go = elsewhereIntent()?.setClassName(app.activityInfo.packageName, app.activityInfo.name) ?: return@row
                try { activity.startActivity(go) }
                catch (err: Exception) { LogFile.failed("PlayerControls.showPlayers", err); android.widget.Toast.makeText(activity, "That player couldn't open it", android.widget.Toast.LENGTH_LONG).show() } // why: shown to the viewer as a message
            }
        }
    }

    private fun audioKind(mime: String?) = SURROUND[mime]?.let { " · $it" } ?: ""

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private fun channelName(count: Int) = CHANNELS[count] ?: "$count channels"

    /** Stream stats, design A "Panel": across the top, so the timeline and buttons stay visible below */
    private fun showStats(from: View) {
        side.close()
        opener = from
        statsPanel = StatsPanel(activity, page)
        // the stats have the screen to themselves: the controls go, the stats keep updating; Back brings them back
        chrome(false)
        ticker.post(tick)
        ticker.removeCallbacks(hide)
    }

    private fun statsColumns() = listOf(pictureColumn(), soundColumn(), connectionColumn(), tvColumn())

    // frames shown per second, measured from the decoder's count (the file only says what it should be)
    private var fpsCount = -1
    private var fpsAt = 0L
    private var fpsNow = 0f

    private fun codecName(mime: String?) = when (mime) {
        null -> null
        MimeTypes.VIDEO_H265 -> "HEVC"
        MimeTypes.VIDEO_H264 -> "H.264"
        MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.VIDEO_DOLBY_VISION -> "HEVC"
        else -> mime.substringAfter('/').removePrefix("x-").uppercase()
    }

    private fun mbps(bits: Int) = "%.1f Mbps".format(bits / 1_000_000f)
    private fun trim(v: Float, unit: String) = "%.3f".format(v).trimEnd('0').trimEnd('.') + " $unit"

    private fun scrubbingSection() = scrubbingRows().let { (status, rows) -> StatsPanel.Section("Thumbnail Scrubbing", listOf<Pair<String, String?>>("Status" to status) + rows) }

    private fun pictureColumn(): StatsPanel.Column {
        val video = exo.videoFormat
        val raw = mutableListOf<String>()
        if (video == null) return StatsPanel.Column("Picture", R.drawable.ic_stats_picture, "Waiting for video", section = scrubbingSection())
        val c = video.colorInfo
        val dv = video.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || video.codecs?.startsWith("dv") == true
        val profile = video.codecs?.let { Regex("""dv\w{2}\.(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val picture = when {
            dv -> "Dolby Vision"
            c?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
            c?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> "SDR"
        }
        val pictureColor = when (picture) { "Dolby Vision" -> dev.icaruslab.marquee.marquee.Ui.ACCENT; "SDR" -> 0xFF9AA0AA.toInt(); else -> 0xFF7DB7FF.toInt() }
        val res = when { video.height >= 2000 || video.width >= 3500 -> "4K"; video.height > 0 -> "${maxOf(video.height, video.width * 9 / 16)}p"; else -> null }
        val chips = listOfNotNull(
            res?.let { StatsPanel.Chip(it, dev.icaruslab.marquee.marquee.Ui.PAPER, true) },
            StatsPanel.Chip(picture + (if (dv && profile != null) " · P$profile" else ""), pictureColor, false),
            codecName(video.sampleMimeType)?.let { StatsPanel.Chip(it, 0xFFB8BDC7.toInt(), false) },
        )
        val space = when (c?.colorSpace) { C.COLOR_SPACE_BT2020 -> "BT.2020"; C.COLOR_SPACE_BT709 -> "BT.709"; C.COLOR_SPACE_BT601 -> "BT.601"; else -> null }
        val depth = c?.lumaBitdepth?.takeIf { it > 0 }?.let { "$it-bit" }
        val counters = exo.videoDecoderCounters?.also { it.ensureUpdated() }
        counters?.let { d ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (fpsCount < 0 || !exo.isPlaying) { fpsCount = d.renderedOutputBufferCount; fpsAt = now; if (!exo.isPlaying) fpsNow = 0f }
            else if (now - fpsAt >= 1000) { fpsNow = (d.renderedOutputBufferCount - fpsCount) * 1000f / (now - fpsAt); fpsCount = d.renderedOutputBufferCount; fpsAt = now }
        }
        val fileFps = video.frameRate.takeIf { it > 0 }
        val fps = listOfNotNull(fileFps?.let { trim(it, "fps") }, fpsNow.takeIf { it > 0 }?.let { "playing %.1f".format(it) }).joinToString(" · ")
        // what the file says, else what's measured as it's read (most MKVs don't say)
        val bitrate = (video.averageBitrate.takeIf { it > 0 } ?: video.bitrate.takeIf { it > 0 })?.let { mbps(it) }
            ?: Bitrates.of(video.id).takeIf { it > 0 }?.let { mbps(it.toInt()) }
        var tvMode: String? = null
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) activity.display?.let { d ->
            val m = d.mode
            tvMode = trim(m.refreshRate, "Hz")
            val hdr = d.hdrCapabilities?.supportedHdrTypes?.map { when (it) { 1 -> "DV"; 2 -> "HDR10"; 3 -> "HLG"; 4 -> "HDR10+"; else -> "type $it" } }.orEmpty()
            raw += "Display ${m.physicalWidth}×${m.physicalHeight} @ %.3f Hz".format(m.refreshRate) + (if (hdr.isNotEmpty()) " · " + hdr.joinToString(", ") else "")
        }
        raw.add(0, listOfNotNull(video.sampleMimeType, video.codecs).joinToString(" · "))
        if (videoDecoder.isNotEmpty()) raw.add(1, videoDecoder + (if (videoDecoder.startsWith("c2.android") || videoDecoder.startsWith("OMX.google")) " · software" else " · hardware"))
        video.peakBitrate.takeIf { it > 0 }?.let { raw += "Peak ${mbps(it)}" }
        counters?.let { raw += "Frames ${it.renderedOutputBufferCount} shown" + (if (it.skippedOutputBufferCount > 0) " · ${it.skippedOutputBufferCount} skipped" else "") }
        return StatsPanel.Column(
            "Picture", R.drawable.ic_stats_picture,
            listOfNotNull(res, picture).joinToString(" · "),
            chips = chips,
            rows = listOf(
                "Size" to (if (video.width > 0) "${video.width} × ${video.height}" else null),
                "Colour" to listOfNotNull(space, depth).joinToString(" · "),
                "Frame rate" to fps,
                "Bitrate" to bitrate,
                "Frames" to counters?.droppedBufferCount?.let { if (it == 0) "none dropped" else "$it dropped" },
                "TV mode" to tvMode,
            ),
            // the scrub pictures sit under the picture they are made from
            section = scrubbingSection(),
            raw = raw,
        )
    }

    private fun soundName(f: androidx.media3.common.Format): String {
        val atmos = listOfNotNull(f.label, f.codecs).any { it.contains("atmos", true) }
        return when (f.sampleMimeType) {
            MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+ Atmos"
            MimeTypes.AUDIO_E_AC3 -> if (atmos) "Dolby Digital+ Atmos" else "Dolby Digital+"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_TRUEHD -> if (atmos) "TrueHD Atmos" else "TrueHD"
            MimeTypes.AUDIO_DTS -> "DTS"
            MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
            MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_FLAC -> "FLAC"
            MimeTypes.AUDIO_MPEG -> "MP3"
            MimeTypes.AUDIO_RAW -> "PCM"
            else -> f.sampleMimeType?.substringAfter('/')?.removePrefix("x-")?.uppercase() ?: "Sound"
        }
    }

    private fun languageName(code: String?) = code?.takeIf { it.isNotEmpty() && it != "und" }?.let { java.util.Locale(it).getDisplayLanguage(java.util.Locale.ENGLISH).ifEmpty { it } }

    private fun soundColumn(): StatsPanel.Column {
        val audio = exo.audioFormat ?: return StatsPanel.Column("Sound", R.drawable.ic_stats_sound, "Waiting for sound")
        val name = soundName(audio)
        val channels = audio.channelCount.takeIf { it > 0 }?.let { channelName(it) }
        val live = TvAudioSink.live
        val chips = listOfNotNull(
            channels?.let { StatsPanel.Chip(it, dev.icaruslab.marquee.marquee.Ui.PAPER, true) },
            when {
                live.isNotEmpty() -> StatsPanel.Chip("Live encode", dev.icaruslab.marquee.marquee.Ui.ACCENT, true)
                audioOut.contains("passthrough") -> StatsPanel.Chip("Passthrough", dev.icaruslab.marquee.marquee.Ui.GO, false)
                audioOut.isNotEmpty() -> StatsPanel.Chip("Decoded", 0xFFB8BDC7.toInt(), false)
                else -> null
            },
        )
        val toTv = if (live.isNotEmpty()) live.substringBefore(" (encoded live") else audioOut.replace(" (passthrough)", "").replace(" (decoded)", "")
        val audioTracks = exo.currentTracks.groups.count { it.type == C.TRACK_TYPE_AUDIO }
        val textTracks = exo.currentTracks.groups.count { it.type == C.TRACK_TYPE_TEXT }
        val sub = exo.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }?.let { g ->
            (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) }
        }
        val raw = listOfNotNull(
            audioDecoder.takeIf { it.isNotEmpty() }?.let { "Decoder $it" },
            "${audio.sampleMimeType} → " + (if (live.isNotEmpty()) "audio/ac3 · live" else audioOut.ifEmpty { "…" }),
            listOfNotNull(audio.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" }, audio.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" }).joinToString(" · ").ifEmpty { null },
        )
        return StatsPanel.Column(
            "Sound", R.drawable.ic_stats_sound, name,
            chips = chips,
            rows = listOf(
                "From file" to listOfNotNull(name, channels).joinToString(" "),
                "To the TV" to toTv,
                "Bitrate" to ((audio.averageBitrate.takeIf { it > 0 } ?: audio.bitrate.takeIf { it > 0 })?.let { "${it / 1000} kbps" }
                    ?: Bitrates.of(audio.id).takeIf { it > 0 }?.let { "${it / 1000} kbps (measured)" }),
                "Language" to listOfNotNull(languageName(audio.language), audio.label?.takeIf { it.isNotEmpty() }).joinToString(" · "),
                "Tracks" to "$audioTracks audio · $textTracks subs",
                "Subtitles" to (sub?.let { listOfNotNull(languageName(it.language), it.label?.takeIf { l -> l.isNotEmpty() }).joinToString(" · ").ifEmpty { "On" } } ?: "Off"),
            ),
            raw = raw,
        )
    }

    /**
     * What the video needs, bits a second: the stream's own figure (an HLS master playlist's BANDWIDTH), or measured as
     * it's read; live HLS often has neither, so then what the last pieces held (LiveLink)
     */
    private fun needsBits(): Long? = exo.videoFormat?.let { v -> (v.averageBitrate.takeIf { it > 0 } ?: v.bitrate.takeIf { it > 0 })?.toLong()
        ?: Bitrates.of(v.id).takeIf { it > 0 } } ?: link.neededBits()

    /** Live: the median delivery of the last segments (× real time), for the source checks' comparison */
    fun liveDelivery(): Float? = link.median()

    private fun linkStatus() = link.verdict(exo.playbackState == androidx.media3.common.Player.STATE_BUFFERING && exo.playWhenReady)

    /**
     * Live TV's Connection: not judged by buffer size (live can't buffer past the live edge) but by
     * whether pieces come faster than they play, the longest gap with nothing coming, and the cushion behind live that
     * rides those gaps out (LiveLink, LiveCushion).
     */
    private fun liveConnectionColumn(): StatsPanel.Column {
        val status = linkStatus()
        val color = if (status == "Smooth") dev.icaruslab.marquee.marquee.Ui.GO else dev.icaruslab.marquee.marquee.Ui.WARN
        val behind = LiveCushion.behindMs(exo)
        val ahead = exo.totalBufferedDuration / 1000f
        val stream = org.json.JSONObject(activity.intent.getStringExtra(PlayerActivity.EXTRA_STREAM) ?: "{}")
        val host = android.net.Uri.parse(exo.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()).host.orEmpty()
        val gap = link.longestGapS()
        val rows = listOf(
                "Cushion" to behind?.let { "%.0f s behind live · %.0f s loaded".format(it / 1000f, ahead) },
                "Longest gap" to "$gap s in the last 2 min" + (behind?.takeIf { gap > 0 }?.let { if (it / 1000 >= 2 * gap) " · cushion covers it" else " · near the cushion" } ?: ""),
                "Delivery" to link.median()?.let { m -> "%.1f× real time (worst %.1f×)".format(m, link.worst() ?: m) },
                "Stream needs" to needsBits()?.let { "%.0f Mbps".format(it / 1_000_000f) },
                "Now" to rateOver(5_000)?.let { "%.0f Mbps".format(it / 1_000_000f) },
                "Stalls" to (if (stalls == 0) "none" else "$stalls"),
                "Started in" to firstFrameMs.takeIf { it >= 0 }?.let { "%.1f s".format(it / 1000f) },
                "From" to statsFrom(stream),
            )
        // debug builds: the rows as the panel shows them, for the emulator checks (no address)
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("stats connection $status | " + rows.joinToString(" | ") { "${it.first}: ${it.second}" })
        // the last 30 s as bars, one a second, with a dashed line at what the stream needs
        val seconds = link.lastSeconds()
        val needs = needsBits()
        val chart = seconds.takeIf { s -> s.any { it > 0 } }?.let { s ->
            StatsPanel.Chart(s, needs, listOfNotNull(
                "Last 30 s · each bar = 1 s",
                needs?.let { "- - -  stream needs %.0f Mbps".format(it / 1_000_000f) },
                // nothing came because nothing was wanted: the buffer is full and the player isn't loading
                if (needs != null && link.peakBits() < needs / 10 && !exo.isLoading && exo.playbackState == androidx.media3.common.Player.STATE_READY)
                    "Nothing needed: buffer full (%.0f s loaded)".format(ahead)
                else "Busiest second: %.0f Mbps".format(link.peakBits() / 1_000_000f),
            ))
        }
        if (LogFile.debugLogging && chart != null) Timber.tag("MarqueeLive").d("stats chart bars ${seconds.size}, needs ${needs ?: 0} bps, peak ${link.peakBits()} bps | ${chart.caption.joinToString(" / ")}")
        return StatsPanel.Column(
            "Connection", R.drawable.ic_player_stats,
            status, color,
            bar = behind?.takeIf { it > 0 }?.let { StatsPanel.Bar(listOf((ahead * 1000f / it).coerceIn(0f, 1f) to color)) },
            rows = rows,
            chart = chart,
            raw = listOfNotNull(
                host.takeIf { it.isNotEmpty() },
                exo.videoFormat?.containerMimeType,
                "Buffer memory %,d of %,d MB".format(StreamBuffer.usedBytes() / 1_048_576, StreamBuffer.capBytes / 1_048_576),
            ),
        )
    }

    private fun connectionColumn(): StatsPanel.Column {
        if (liveBehind != null) return liveConnectionColumn()
        val ahead = exo.totalBufferedDuration / 1000f
        // What it fills up to: Load ahead, or the seconds the memory cap holds of this stream, whichever is
        // less (a 100 Mbps remux fits about 15 s in 192 MB). Bytes per second: the buffer's running average.
        val fits = if (bufferBytesPerSec > 0f && StreamBuffer.capBytes > 0) StreamBuffer.capBytes / bufferBytesPerSec else Float.MAX_VALUE
        val target = minOf(StreamBuffer.maxMs / 1000f, fits).coerceAtLeast(ahead)
        val now = rateOver(5_000)
        val needs = exo.videoFormat?.let { v -> (v.averageBitrate.takeIf { it > 0 } ?: v.bitrate.takeIf { it > 0 })?.toLong()
            ?: Bitrates.of(v.id).takeIf { it > 0 } }
        // Buffering: stalled waiting for data. Slow connection: playing, but data arrives slower than the
        // video needs and under 15 s is buffered. Smooth: everything else (past stalls stay in the Stalls row).
        val status = when {
            exo.playbackState == androidx.media3.common.Player.STATE_BUFFERING && exo.playWhenReady -> "Buffering"
            now != null && needs != null && now < needs && ahead < 15f -> "Slow connection"
            else -> "Smooth"
        }
        val color = if (status == "Smooth") dev.icaruslab.marquee.marquee.Ui.GO else dev.icaruslab.marquee.marquee.Ui.WARN
        val stream = org.json.JSONObject(activity.intent.getStringExtra(PlayerActivity.EXTRA_STREAM) ?: "{}")
        val host = android.net.Uri.parse(stream.optString("url")).host.orEmpty()
        val from = statsFrom(stream)
        val rows = listOf(
                "Buffered" to "%.0f of %.0f s".format(ahead, target),
                // what really arrives (Android's byte count for this app), against what the video needs
                "Now" to now?.let { "%.0f Mbps".format(it / 1_000_000f) },
                "Fastest seen" to rxPeak.takeIf { it > 0 }?.let { "%.0f Mbps".format(it / 1_000_000f) },
                "Stream needs" to needs?.let { "%.0f Mbps".format(it / 1_000_000f) },
                "While loading" to bandwidth.takeIf { it > 0 }?.let { "%.0f Mbps".format(it / 1_000_000f) },
                "Stalls" to (if (stalls == 0) "none" else "$stalls"),
                "Started in" to firstFrameMs.takeIf { it >= 0 }?.let { "%.1f s".format(it / 1000f) },
                // Fast start: whether the whole file's index (at its end) has come yet
                "End index" to endIndex?.invoke(),
                "From" to from,
            )
        // debug builds: the film column's rows, so the emulator checks can tell it from live's (no address)
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("stats film connection $status | " + rows.joinToString(" | ") { "${it.first}: ${it.second}" })
        return StatsPanel.Column(
            "Connection", R.drawable.ic_player_stats,
            status, color,
            bar = StatsPanel.Bar(listOf((ahead / target) to color)),
            rows = rows,
            raw = listOfNotNull(
                host.takeIf { it.isNotEmpty() },
                exo.videoFormat?.containerMimeType,
                "Buffer memory %,d of %,d MB".format(StreamBuffer.usedBytes() / 1_048_576, StreamBuffer.capBytes / 1_048_576),
                // only when Load ahead doesn't fit in the memory cap for this file
                if (fits < StreamBuffer.maxMs / 1000f) "Limited to %.0f s by the %d MB memory cap, see Settings".format(fits, StreamBuffer.capBytes / 1_048_576) else null,
            ),
        )
    }

    // ---- What Marquee costs the TV: memory and CPU (the TV keeps the GPU's load private) ----
    // Read on a background thread about once a second while the stats show; the panel shows the last reading.
    private var cpuTicks = -1L
    @Volatile private var cpuText: String? = null
    @Volatile private var pss = 0L
    private var pssAt = 0L
    private var cpuAt = 0L
    @Volatile private var memTotal = 1L
    @Volatile private var memFree = 0L
    private val sampling = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var sampledAt = 0L

    private fun sampleTv() {
        val am = activity.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        memTotal = mi.totalMem.coerceAtLeast(1); memFree = mi.availMem
        val t = android.os.SystemClock.elapsedRealtime()
        if (t - pssAt > 3000) { pss = android.os.Debug.getPss() * 1024L; pssAt = t } // (slow to read: every 3 s)
        // CPU: this app's share of all cores since the last look (the TV keeps other apps' figures private)
        try {
            val f = java.io.File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ')
            val ticks = f[11].toLong() + f[12].toLong() // utime + stime
            if (cpuTicks >= 0 && t - cpuAt >= 1000) {
                val hz = android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK).coerceAtLeast(1)
                val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                val pct = (ticks - cpuTicks) * 1000.0 / hz / (t - cpuAt) * 100 / cores
                cpuText = "%.0f%% of %d cores".format(pct, cores)
            }
            if (cpuTicks < 0 || t - cpuAt >= 1000) { cpuTicks = ticks; cpuAt = t }
        } catch (err: Exception) { LogFile.failed("PlayerControls.sampleTv", err); cpuText = null } // why: no CPU reading on this device: the line is left out
        if (LogFile.debugLogging) Timber.tag("MarqueeStats").d("memory and CPU read on ${Thread.currentThread().name}")
    }

    private fun tvColumn(): StatsPanel.Column {
        val t = android.os.SystemClock.elapsedRealtime()
        if (t - sampledAt >= 1000 && sampling.compareAndSet(false, true)) {
            sampledAt = t
            statsReader.execute { try { sampleTv() } catch (err: Exception) { LogFile.failed("PlayerControls.tvColumn", err) } finally { sampling.set(false) } } // why: one stats sample lost; the next tick reads again
        }
        val mine = pss // this app's own share (PSS)
        val total = memTotal
        val free = memFree
        val others = (total - free - mine).coerceAtLeast(0)
        fun mb(b: Long) = "%,d MB".format(b / 1_048_576)
        val slate = 0xFF5A6478.toInt()
        return StatsPanel.Column(
            "This TV", R.drawable.ic_mq_tv,
            "${mb(free)} free",
            bar = StatsPanel.Bar(
                listOf(mine.toFloat() / total to dev.icaruslab.marquee.marquee.Ui.ACCENT, others.toFloat() / total to slate),
                listOf("Marquee ${mb(mine)}" to dev.icaruslab.marquee.marquee.Ui.ACCENT, "Other apps ${mb(others)}" to slate),
            ),
            rows = listOf(
                "CPU" to cpuText,
                "Memory" to "${mb(total)} total",
            ),
            raw = listOf("PSS ${mb(mine)} · availMem ${mb(free)}"),
        )
    }

    private companion object {
        /** Stats for nerds reads memory and CPU here, off the main thread */
        val statsReader: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "marquee-stats") }
        const val HIDE_AFTER_MS = 6000L
        /** A chapter card's width (dp), and the picked one's */
        const val CARD_W = 176
        const val CARD_BIG = 224
        const val CARD_GAP = 14
        /** Info open or shut, as left on this TV */
        const val INFO_KEY = "player_info"
        /** How long the scrub card stays after the last Left or Right is let go */
        const val CARD_LINGER_MS = 1500L
        /** How long after the last Left/Right the video seeks (Android TV and YouTube use about a second) */
        const val FIND = "Find subtitles"
        val ARROWS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val FITS = listOf("Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT, "Crop" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM, "Stretch" to AspectRatioFrameLayout.RESIZE_MODE_FILL)
        /** Subtitle languages listed first in Find subtitles */
        val PREFERRED = listOf("eng", "en", "hin", "hi")
        val CHANNELS = mapOf(1 to "Mono", 2 to "Stereo", 6 to "5.1", 8 to "7.1")
        val SURROUND = mapOf(
            MimeTypes.AUDIO_AC3 to "Dolby Digital", MimeTypes.AUDIO_E_AC3 to "Dolby Digital+", MimeTypes.AUDIO_E_AC3_JOC to "Dolby Digital+",
            MimeTypes.AUDIO_TRUEHD to "TrueHD", MimeTypes.AUDIO_DTS to "DTS", MimeTypes.AUDIO_DTS_HD to "DTS", MimeTypes.AUDIO_DTS_EXPRESS to "DTS",
        )
        const val PAINT_EVERY_MS = 500L
        /** How far the subtitles move up while the controls are on screen */
        const val SUBTITLE_LIFT_DP = 110
    }
}

/**
 * Stats for nerds > Connection > From: the card's provider (the add-on the source came from, or your own server's
 * name), never a host name; the host only when the stream names none.
 */
fun statsFrom(stream: org.json.JSONObject): String {
    val named = stream.optString("provider").trim()
    return named.ifEmpty { android.net.Uri.parse(stream.optString("url")).host.orEmpty() }
}
