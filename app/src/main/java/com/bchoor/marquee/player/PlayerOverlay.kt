package com.bchoor.marquee.player

import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.TrafficStats
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.notdxbi.dxbi.tv.AudioMemory
import com.notdxbi.dxbi.tv.Bitrates
import com.notdxbi.dxbi.tv.R
import com.notdxbi.dxbi.tv.StatsPanel
import com.notdxbi.dxbi.tv.SubOverlay
import com.notdxbi.dxbi.tv.TvAudioSink
import com.notdxbi.dxbi.tv.marquee.Emby
import com.notdxbi.dxbi.tv.marquee.Play
import com.notdxbi.dxbi.tv.marquee.Prefs
import com.notdxbi.dxbi.tv.marquee.ScrubThumbs
import com.notdxbi.dxbi.tv.marquee.Ui
import com.notdxbi.dxbi.tv.marquee.dp
import com.notdxbi.dxbi.tv.marquee.round
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Marquee-native programmatic player overlay built strictly with [Ui] tokens (zero XML layouts).
 *
 * Visual layout (v3):
 * - Top gradient scrim: Space Grotesk title + single muted meta line (`2h 46m · 4K DV · …` +
 *   optional mint `Your Copy` pill) on the left; wall clock + `Ends at` on the right.
 * - Floating 16:9 scrub-preview card anchored above [ScrubBar] during scrubbing.
 * - Slim tangerine [ScrubBar] flanked by elapsed and `-remaining` tabular timestamps.
 * - Single-row bottom control dock: bare white icons at rest (no borders, no permanent labels),
 *   solid white circular pill on the single focused icon, and one centered focus-hint label.
 * - Right-edge [Ui.SHEET] picker drawer for Subtitles, Audio, Picture, and Speed; top 4-column
 *   [StatsPanel] for stream telemetry.
 */
@OptIn(UnstableApi::class)
class PlayerOverlay(
    private val activity: WatchActivity,
    private val host: FrameLayout,
    private val player: ExoPlayer,
    private val frameCrop: FrameCrop,
    private val audioEnhance: AudioEnhance,
    private val subOverlay: SubOverlay,
    private val spec: StreamSpec,
) {
    data class StreamSpec(
        val title: String,
        val episode: String,
        val badgeLine: String,
        val provider: String,
        val sourceKey: String,
        val localCopy: Boolean,
        val hasNext: Boolean,
        val nextTitle: String,
        val showClock: Boolean,
    )

    private val ctx: Context = activity
    private fun dp(v: Int): Int = ctx.dp(v)
    private val handler = Handler(Looper.getMainLooper())
    private val headFont: Typeface = ResourcesCompat.getFont(ctx, R.font.space_grotesk_bold) ?: Typeface.DEFAULT_BOLD
    private val mediumFont: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    // Root containers
    val root = FrameLayout(ctx)
    private val topScrim: LinearLayout
    private val bottomScrim: LinearLayout
    private val topHeader: LinearLayout
    private val titleView: TextView
    private val metaRow: LinearLayout
    private val metaLineView: TextView
    private val localBadge: TextView
    private val clockView: TextView

    // Loading pill & center flash
    private val loadingBar: TextView
    private val flashPill: TextView

    // Scrubbing preview card + timeline
    private val scrubLane: FrameLayout
    private val previewCard: LinearLayout
    private val previewImage: ImageView
    private val previewTime: TextView
    private val timeNow: TextView
    private val scrubBar: ScrubBar
    private val timeLeft: TextView

    // Bottom dock
    private val dockRow: FrameLayout
    private val leftButtons = mutableListOf<DockButton>()
    private val rightButtons = mutableListOf<DockButton>()
    private val allButtons = mutableListOf<DockButton>()
    private val btnPlay: DockButton
    private val btnRestart: DockButton
    private val btnRew: DockButton
    private val btnFwd: DockButton
    private val btnNext: DockButton
    private val btnStats: DockButton
    private val btnPicture: DockButton
    private val btnSpeed: DockButton
    private val btnSubs: DockButton
    private val btnAudio: DockButton
    private val btnSources: DockButton
    private val btnExternal: DockButton
    private val centerHint: TextView

    // Right-edge sheet drawer (Subtitles / Audio / Picture / Speed)
    private var sheetView: LinearLayout? = null
    private var sheetRows: List<View> = emptyList()
    private var sheetReturnFocus: View? = null

    // Top 4-column Nerd Stats panel
    private var statsPanel: StatsPanel? = null
    private var statsTick: Runnable? = null

    // State
    var controlsVisible = false
        private set
    private var scrubbing = false
    private var scrubTargetMs = -1L
    private var scrubHeldSince = 0L
    private var scrubDir = 0
    private var scrubFromPause = false
    private var thumbs: ScrubThumbs? = null
    private var subtitleDelayMs = 0L
    private var lastShownDurationMs = 0L

    // Telemetry state for StatsPanel
    private var startedAtMs = SystemClock.elapsedRealtime()
    private var firstFrameAtMs = 0L
    private var stallCount = 0
    private var lastRxBytes = TrafficStats.getUidRxBytes(Process.myUid()).coerceAtLeast(0L)
    private var lastRxTimeMs = SystemClock.elapsedRealtime()
    private var dlBps = 0L
    private var lastCpuTicks = readProcCpuTicks()
    private var lastCpuWallMs = SystemClock.elapsedRealtime()
    private var cpuPct = 0

    private val autoHideTask = Runnable { if (controlsVisible && !scrubbing && sheetView == null && statsPanel == null && player.isPlaying) hideControls() }
    private val settleSeekTask = Runnable { commitScrub(fromOk = false) }
    private val clearFlashTask = Runnable { flashPill.visibility = View.GONE }
    private val uiTick = object : Runnable {
        override fun run() {
            if (controlsVisible) refreshTimeline()
            if (player.isPlaying) sampleDownloadRate()
            handler.postDelayed(this, 500L)
        }
    }

    val currentSubtitleDelayMs: Long get() = subtitleDelayMs
    val isSheetOpen: Boolean get() = sheetView != null
    val isStatsOpen: Boolean get() = statsPanel != null

    init {
        // ---- Top scrim + header ----
        topScrim = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Ui.MENU_OPEN, Ui.PANEL, Ui.NAVY_CLEAR),
            )
            setPadding(dp(44), dp(28), dp(44), dp(36))
            visibility = View.GONE
        }

        topHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }

        val leftHead = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleView = TextView(ctx).apply {
            text = spec.title
            typeface = headFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTextColor(Ui.TEXT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        leftHead.addView(titleView)

        metaRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        metaLineView = TextView(ctx).apply {
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Ui.MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        localBadge = TextView(ctx).apply {
            text = "Your Copy"
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Ui.BG)
            background = round(Ui.GO, 10, ctx)
            setPadding(dp(9), dp(2), dp(9), dp(2))
            visibility = if (spec.localCopy) View.VISIBLE else View.GONE
        }
        metaRow.addView(metaLineView)
        metaRow.addView(
            localBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10)
            },
        )
        leftHead.addView(metaRow)

        clockView = TextView(ctx).apply {
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Ui.MUTED)
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
            visibility = if (spec.showClock) View.VISIBLE else View.GONE
        }

        topHeader.addView(leftHead, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topHeader.addView(
            clockView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(20)
                topMargin = dp(4)
            },
        )
        topScrim.addView(topHeader, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- Bottom scrim + scrub preview + timeline + dock ----
        bottomScrim = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Ui.MENU_OPEN, Ui.PANEL, Ui.NAVY_CLEAR),
            )
            setPadding(dp(44), dp(24), dp(44), dp(26))
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
        }

        // Floating 16:9 scrub preview card above timeline
        scrubLane = FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
            visibility = View.INVISIBLE
        }
        previewCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = round(Ui.PANEL, 12, ctx, stroke = 1, strokeColor = Ui.FILL_FOCUSED)
            setPadding(dp(4), dp(4), dp(4), dp(6))
        }
        previewImage = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Ui.BG)
        }
        previewTime = TextView(ctx).apply {
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Ui.TEXT)
            fontFeatureSettings = "tnum"
            setPadding(dp(8), dp(4), dp(8), 0)
        }
        previewCard.addView(previewImage, LinearLayout.LayoutParams(dp(192), dp(108)))
        previewCard.addView(previewTime, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scrubLane.addView(previewCard, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        bottomScrim.addView(
            scrubLane,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(142)).apply { bottomMargin = dp(8) },
        )

        // Timeline row: elapsed | ScrubBar | -remaining
        val timeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        timeNow = TextView(ctx).apply {
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Ui.TEXT)
            fontFeatureSettings = "tnum"
            minWidth = dp(64)
            gravity = Gravity.START
        }
        scrubBar = ScrubBar(ctx).apply {
            contentDescription = "Seek bar"
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    centerHint.text = "Timeline"
                    resetAutoHide()
                }
            }
        }
        timeLeft = TextView(ctx).apply {
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Ui.MUTED)
            fontFeatureSettings = "tnum"
            minWidth = dp(64)
            gravity = Gravity.END
        }
        timeRow.addView(timeNow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        timeRow.addView(
            scrubBar,
            LinearLayout.LayoutParams(0, dp(28), 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
            },
        )
        timeRow.addView(timeLeft, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bottomScrim.addView(timeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Bottom control dock (borderless bare white icons at rest; solid white circle only when focused)
        dockRow = FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
        }
        val leftGroup = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val rightGroup = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        btnPlay = dockButton(R.drawable.ic_mp_pause, "Pause") { togglePlayPause() }
        btnRestart = dockButton(R.drawable.ic_restart, "Restart") {
            player.seekTo(0L)
            player.play()
            flash("Restarted")
            refreshTimeline()
        }
        btnRew = dockButton(R.drawable.ic_mp_rew10, "Back 10 s") { jumpBy(-10_000L) }
        btnFwd = dockButton(R.drawable.ic_mp_fwd10, "Forward 10 s") { jumpBy(10_000L) }
        btnNext = dockButton(R.drawable.ic_mp_next, "Next episode") { activity.playNextEpisode() }.apply {
            visibility = if (spec.hasNext) View.VISIBLE else View.GONE
        }

        btnStats = dockButton(R.drawable.ic_mp_stats, "Stream stats") { toggleStats() }
        btnPicture = dockButton(R.drawable.ic_mp_picture, "Picture") { openPictureSheet(btnPicture) }
        btnSpeed = dockButton(R.drawable.ic_mp_speed, "Speed") { openSpeedSheet(btnSpeed) }
        btnSubs = dockButton(R.drawable.ic_mp_subtitles, "Subtitles") { openSubtitlesSheet(btnSubs) }
        btnAudio = dockButton(R.drawable.ic_mp_audio, "Audio") { openAudioSheet(btnAudio) }
        btnSources = dockButton(R.drawable.ic_sources, "Sources") { activity.openSourcesOverlay() }
        btnExternal = dockButton(R.drawable.ic_external, "External player") { activity.openExternalPlayer() }

        leftButtons += listOf(btnPlay, btnRestart, btnRew, btnFwd, btnNext)
        rightButtons += listOf(btnStats, btnPicture, btnSpeed, btnSubs, btnAudio, btnSources, btnExternal)
        allButtons += leftButtons + rightButtons

        leftButtons.forEachIndexed { idx, b ->
            leftGroup.addView(b, LinearLayout.LayoutParams(dp(46), dp(46)).apply { if (idx > 0) marginStart = dp(6) })
        }
        rightButtons.forEachIndexed { idx, b ->
            rightGroup.addView(b, LinearLayout.LayoutParams(dp(46), dp(46)).apply { if (idx > 0) marginStart = dp(6) })
        }

        centerHint = TextView(ctx).apply {
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Ui.MUTED)
            maxLines = 1
            gravity = Gravity.CENTER
        }

        dockRow.addView(leftGroup, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
        dockRow.addView(centerHint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        dockRow.addView(rightGroup, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))

        bottomScrim.addView(
            dockRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(10) },
        )

        // Loading pill (bottom-center while buffering before first frame)
        loadingBar = TextView(ctx).apply {
            typeface = mediumFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Ui.TEXT)
            background = round(Ui.PANEL, 20, ctx, stroke = 1, strokeColor = Ui.FILL_FOCUSED)
            setPadding(dp(18), dp(9), dp(18), dp(9))
            text = "Opening stream…"
            visibility = View.VISIBLE
        }

        // Brief action flash pill (center)
        flashPill = TextView(ctx).apply {
            typeface = headFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Ui.TEXT)
            background = round(Ui.PANEL, 24, ctx, stroke = 1, strokeColor = Ui.FILL_FOCUSED)
            setPadding(dp(22), dp(10), dp(22), dp(10))
            visibility = View.GONE
        }

        root.addView(topScrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(bottomScrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(loadingBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(38)
        })
        root.addView(flashPill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        host.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        refreshMetaLine()
        refreshPlayIcon()
        handler.post(uiTick)
    }

    private fun dockButton(@DrawableRes iconRes: Int, label: String, onClick: () -> Unit): DockButton {
        val btn = DockButton(ctx, iconRes, label).apply {
            setOnClickListener {
                resetAutoHide()
                onClick()
            }
            setOnFocusChangeListener { _, hasFocus ->
                updateVisual(hasFocus)
                if (hasFocus) {
                    centerHint.text = labelText
                    resetAutoHide()
                }
            }
        }
        return btn
    }

    fun setThumbs(t: ScrubThumbs?) {
        thumbs = t
        if (scrubbing) updatePreviewCard()
    }

    fun setLoading(message: String?) {
        if (message.isNullOrEmpty()) {
            loadingBar.visibility = View.GONE
        } else {
            loadingBar.text = message
            loadingBar.visibility = View.VISIBLE
        }
    }

    fun onFirstFrame() {
        if (firstFrameAtMs == 0L) firstFrameAtMs = SystemClock.elapsedRealtime()
        loadingBar.visibility = View.GONE
        refreshMetaLine()
    }

    fun onStall() {
        if (firstFrameAtMs > 0L) stallCount++
    }

    fun onPlaybackStateChanged() {
        refreshPlayIcon()
        refreshMetaLine()
        if (player.isPlaying) {
            resetAutoHide()
        } else if (player.playbackState == Player.STATE_READY) {
            handler.removeCallbacks(autoHideTask)
        }
    }

    fun showControls(focus: View = btnPlay) {
        if (!controlsVisible) {
            controlsVisible = true
            topScrim.visibility = if (statsPanel == null) View.VISIBLE else View.GONE
            bottomScrim.visibility = View.VISIBLE
        }
        refreshPlayIcon()
        refreshMetaLine()
        refreshTimeline()
        focus.requestFocus()
        resetAutoHide()
    }

    fun hideControls() {
        controlsVisible = false
        scrubbing = false
        scrubBar.scrubMs = -1L
        scrubLane.visibility = View.INVISIBLE
        topScrim.visibility = View.GONE
        bottomScrim.visibility = View.GONE
        handler.removeCallbacks(autoHideTask)
    }

    fun togglePlayPause() {
        if (player.isPlaying) {
            player.pause()
            showControls(btnPlay)
        } else {
            player.play()
            refreshPlayIcon()
            resetAutoHide()
        }
    }

    fun flash(text: String) {
        flashPill.text = text
        flashPill.visibility = View.VISIBLE
        handler.removeCallbacks(clearFlashTask)
        handler.postDelayed(clearFlashTask, 900L)
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val action = event.action

        // 1. Right-edge picker sheet owns D-pad when open
        sheetView?.let { sheet ->
            if (action == KeyEvent.ACTION_DOWN) {
                when (code) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                        closeSheet()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        moveSheetFocus(if (code == KeyEvent.KEYCODE_DPAD_UP) -1 else +1)
                        return true
                    }
                }
            }
            return false
        }

        // 2. Nerd Stats panel owns OK (toggle details) and Back (close) when open
        statsPanel?.let { panel ->
            if (action == KeyEvent.ACTION_DOWN) {
                when (code) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                        closeStats()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        panel.toggleDetails()
                        refreshStats()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        btnStats.requestFocus()
                        return true
                    }
                }
            }
            return false
        }

        // 3. Scrubbing release: start 1s settle debounce on Left/Right UP
        if (action == KeyEvent.ACTION_UP && scrubbing && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            scrubDir = 0
            scrubHeldSince = 0L
            handler.removeCallbacks(settleSeekTask)
            handler.postDelayed(settleSeekTask, SETTLE_MS)
            return true
        }

        if (action != KeyEvent.ACTION_DOWN) return false

        // Media transport keys always work
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlayPause(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); refreshPlayIcon(); resetAutoHide(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); showControls(btnPlay); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { stepScrub(-1); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { stepScrub(+1); return true }
        }

        // 4. Hidden controls state
        if (!controlsVisible) {
            return when (code) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    togglePlayPause()
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    stepScrub(-1)
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    stepScrub(+1)
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                    showControls(btnPlay)
                    true
                }
                else -> false
            }
        }

        // 5. Visible controls state
        resetAutoHide()
        when (code) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (scrubbing) {
                    cancelScrub()
                } else {
                    hideControls()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (scrubbing) {
                    commitScrub(fromOk = true)
                    return true
                }
                if (scrubBar.hasFocus()) {
                    togglePlayPause()
                    return true
                }
                return false
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (scrubbing || scrubBar.hasFocus()) {
                    stepScrub(-1)
                    return true
                }
                moveDockFocus(-1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (scrubbing || scrubBar.hasFocus()) {
                    stepScrub(+1)
                    return true
                }
                moveDockFocus(+1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!scrubBar.hasFocus()) {
                    scrubBar.requestFocus()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (scrubBar.hasFocus()) {
                    if (scrubbing) commitScrub(fromOk = false)
                    btnPlay.requestFocus()
                }
                return true
            }
        }
        return false
    }

    private fun moveDockFocus(delta: Int) {
        val visible = allButtons.filter { it.visibility == View.VISIBLE }
        if (visible.isEmpty()) return
        val cur = visible.indexOfFirst { it.hasFocus() }
        val nextIdx = if (cur < 0) 0 else (cur + delta).coerceIn(0, visible.lastIndex)
        visible[nextIdx].requestFocus()
    }

    private fun stepScrub(dir: Int) {
        val dur = player.duration
        if (dur <= 0L) return
        val now = SystemClock.elapsedRealtime()
        if (!scrubbing) {
            scrubbing = true
            scrubFromPause = !player.isPlaying
            scrubTargetMs = player.currentPosition.coerceIn(0L, dur)
            scrubHeldSince = now
            scrubDir = dir
            showControls(scrubBar)
            scrubLane.visibility = View.VISIBLE
        } else if (dir != scrubDir) {
            scrubDir = dir
            scrubHeldSince = now
        } else if (scrubHeldSince == 0L) {
            scrubHeldSince = now
        }

        val steps = Prefs.scrubSteps
        val heldMs = (now - scrubHeldSince).coerceAtLeast(0L)
        val tier = (heldMs / 1500L).toInt().coerceIn(0, steps.lastIndex)
        val stepMs = steps[tier] * 1000L
        scrubTargetMs = (scrubTargetMs + dir * stepMs).coerceIn(0L, dur)

        scrubBar.scrubMs = scrubTargetMs
        timeNow.text = formatTime(scrubTargetMs)
        timeLeft.text = "-${formatTime((dur - scrubTargetMs).coerceAtLeast(0L))}"
        updatePreviewCard()

        handler.removeCallbacks(settleSeekTask)
        handler.postDelayed(settleSeekTask, SETTLE_MS)
        handler.removeCallbacks(autoHideTask)
    }

    private fun commitScrub(fromOk: Boolean) {
        if (!scrubbing) return
        val target = scrubTargetMs
        val wasPaused = scrubFromPause
        scrubbing = false
        scrubTargetMs = -1L
        scrubHeldSince = 0L
        scrubDir = 0
        scrubBar.scrubMs = -1L
        scrubLane.visibility = View.INVISIBLE
        handler.removeCallbacks(settleSeekTask)

        if (target >= 0L) {
            player.seekTo(target)
        }
        // PR #149 parity: pressing OK to commit a scrub from pause resumes playback
        if (fromOk && wasPaused) {
            player.play()
            refreshPlayIcon()
            hideControls()
        } else {
            refreshTimeline()
            resetAutoHide()
        }
    }

    private fun cancelScrub() {
        scrubbing = false
        scrubTargetMs = -1L
        scrubHeldSince = 0L
        scrubDir = 0
        scrubBar.scrubMs = -1L
        scrubLane.visibility = View.INVISIBLE
        handler.removeCallbacks(settleSeekTask)
        refreshTimeline()
        resetAutoHide()
    }

    private fun updatePreviewCard() {
        val target = if (scrubTargetMs >= 0L) scrubTargetMs else player.currentPosition
        previewTime.text = formatTime(target)
        val bmp: Bitmap? = thumbs?.at(target)
        if (bmp != null) {
            previewImage.setImageBitmap(bmp)
            previewImage.visibility = View.VISIBLE
        } else {
            previewImage.visibility = View.GONE
        }
        previewCard.post {
            val barLoc = IntArray(2)
            val laneLoc = IntArray(2)
            scrubBar.getLocationInWindow(barLoc)
            scrubLane.getLocationInWindow(laneLoc)
            val centerX = (barLoc[0] - laneLoc[0]) + scrubBar.headX()
            val cardW = previewCard.width.coerceAtLeast(dp(84))
            val maxX = (scrubLane.width - cardW).coerceAtLeast(0).toFloat()
            previewCard.translationX = (centerX - cardW / 2f).coerceIn(0f, maxX)
        }
    }

    private fun jumpBy(deltaMs: Long) {
        val dur = player.duration
        if (dur <= 0L) return
        val next = (player.currentPosition + deltaMs).coerceIn(0L, dur)
        player.seekTo(next)
        flash(if (deltaMs < 0) "-10 s" else "+10 s")
        refreshTimeline()
    }

    private fun refreshPlayIcon() {
        val playing = player.isPlaying
        btnPlay.setIconAndLabel(
            if (playing) R.drawable.ic_mp_pause else R.drawable.ic_mp_play,
            if (playing) "Pause" else "Play",
        )
        if (btnPlay.hasFocus()) centerHint.text = btnPlay.labelText
    }

    private fun refreshMetaLine() {
        val dur = player.duration.takeIf { it > 0L } ?: lastShownDurationMs
        if (dur > 0L) lastShownDurationMs = dur
        val parts = mutableListOf<String>()
        if (spec.episode.isNotEmpty()) parts += spec.episode
        if (dur > 0L) parts += formatRuntime(dur)
        if (spec.badgeLine.isNotEmpty()) {
            parts += spec.badgeLine
        } else {
            player.videoFormat?.let { vf ->
                val res = when {
                    vf.height >= 2000 || vf.width >= 3500 -> "4K"
                    vf.height >= 1000 -> "1080p"
                    vf.height >= 700 -> "720p"
                    else -> ""
                }
                if (res.isNotEmpty()) parts += res
            }
            if (TvAudioSink.live.isNotEmpty()) {
                parts += "Dolby Digital 5.1 (Live)"
            }
        }
        metaLineView.text = parts.joinToString("  ·  ")
    }

    private fun refreshTimeline() {
        val dur = player.duration.coerceAtLeast(0L)
        val pos = player.currentPosition.coerceAtLeast(0L)
        val buf = player.bufferedPosition.coerceAtLeast(0L)
        scrubBar.durationMs = dur
        scrubBar.positionMs = pos
        scrubBar.bufferedMs = buf

        if (!scrubbing) {
            timeNow.text = formatTime(pos)
            timeLeft.text = if (dur > 0L) "-${formatTime((dur - pos).coerceAtLeast(0L))}" else ""
        }
        if (spec.showClock) {
            val fmt = DateFormat.getTimeInstance(DateFormat.SHORT)
            val nowMs = System.currentTimeMillis()
            val remMs = if (dur > pos) dur - pos else 0L
            clockView.text = if (remMs > 60_000L) {
                "${fmt.format(Date(nowMs))}  ·  Ends at ${fmt.format(Date(nowMs + remMs))}"
            } else {
                fmt.format(Date(nowMs))
            }
        }
    }

    private fun resetAutoHide() {
        handler.removeCallbacks(autoHideTask)
        if (player.isPlaying && !scrubbing && sheetView == null && statsPanel == null) {
            handler.postDelayed(autoHideTask, AUTO_HIDE_MS)
        }
    }

    // ---- Right-edge Ui.SHEET picker drawer ----

    private data class SheetOption(val title: String, val detail: String? = null, val selected: Boolean = false, val action: () -> Unit)

    private fun moveSheetFocus(delta: Int) {
        if (sheetRows.isEmpty()) return
        val cur = sheetRows.indexOfFirst { it.hasFocus() }
        val next = if (cur < 0) 0 else (cur + delta).coerceIn(0, sheetRows.lastIndex)
        sheetRows[next].requestFocus()
    }

    private fun openSheet(header: String, anchor: View, options: List<SheetOption>) {
        closeSheet(restoreFocus = false)
        sheetReturnFocus = anchor
        handler.removeCallbacks(autoHideTask)

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Ui.SHEET_PANEL, 16, ctx, stroke = 1, strokeColor = Ui.FILL_FOCUSED)
            setPadding(dp(20), dp(20), dp(20), dp(18))
        }

        val heading = TextView(ctx).apply {
            text = header
            typeface = headFont
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Ui.TEXT)
            setPadding(dp(4), 0, dp(4), dp(12))
        }
        panel.addView(heading)

        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val rows = mutableListOf<View>()
        var initialFocus: View? = null

        options.forEach { opt ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isClickable = true
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = round(if (opt.selected) Ui.FILL_FOCUSED else Ui.CLEAR, 10, ctx)
            }
            val dot = TextView(ctx).apply {
                text = if (opt.selected) "●" else ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(Ui.ACCENT)
                minWidth = dp(18)
            }
            val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val title = TextView(ctx).apply {
                text = opt.title
                typeface = mediumFont
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(Ui.TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(title)
            val detailView = opt.detail?.takeIf { it.isNotEmpty() }?.let { d ->
                TextView(ctx).apply {
                    text = d
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(Ui.MUTED)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }.also { textCol.addView(it) }
            }
            row.addView(dot)
            row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            row.setOnFocusChangeListener { _, focused ->
                row.background = round(if (focused) Color.WHITE else if (opt.selected) Ui.FILL_FOCUSED else Ui.CLEAR, 10, ctx)
                title.setTextColor(if (focused) Ui.BG else Ui.TEXT)
                detailView?.setTextColor(if (focused) Ui.SUB_ON_WHITE else Ui.MUTED)
                dot.setTextColor(if (focused) Ui.BG else Ui.ACCENT)
            }
            row.setOnClickListener { opt.action() }
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            })
            rows += row
            if (initialFocus == null && opt.selected) initialFocus = row
        }

        scroll.addView(list)
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val lp = FrameLayout.LayoutParams(dp(Ui.SHEET_W), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END).apply {
            setMargins(0, dp(24), dp(24), dp(24))
        }
        root.addView(panel, lp)
        sheetView = panel
        sheetRows = rows
        (initialFocus ?: rows.firstOrNull())?.requestFocus()
    }

    fun closeSheet(restoreFocus: Boolean = true) {
        sheetView?.let { root.removeView(it) }
        sheetView = null
        sheetRows = emptyList()
        if (restoreFocus) {
            sheetReturnFocus?.requestFocus()
            resetAutoHide()
        }
        sheetReturnFocus = null
    }

    private fun openPictureSheet(anchor: View) {
        val opts = FrameCrop.Mode.entries.map { m ->
            SheetOption(
                title = m.label,
                selected = frameCrop.mode == m,
            ) {
                frameCrop.setMode(m)
                closeSheet()
                flash("Picture: ${m.label}")
            }
        }
        openSheet("Picture", anchor, opts)
    }

    private fun openSpeedSheet(anchor: View) {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val cur = player.playbackParameters.speed
        val opts = speeds.map { s ->
            val label = if (s == 1.0f) "Normal (1×)" else "${s}×"
            SheetOption(title = label, selected = kotlin.math.abs(cur - s) < 0.01f) {
                player.setPlaybackSpeed(s)
                closeSheet()
                flash("Speed: $label")
            }
        }
        openSheet("Playback speed", anchor, opts)
    }

    private fun openAudioSheet(anchor: View) {
        val opts = mutableListOf<SheetOption>()
        // Sound enhancement presets
        AudioEnhance.Preset.entries.forEach { preset ->
            opts += SheetOption(
                title = "Sound: ${preset.label}",
                selected = audioEnhance.preset == preset,
            ) {
                audioEnhance.preset = preset
                closeSheet()
                flash("Sound: ${preset.label}")
            }
        }
        // Embedded audio tracks
        val tracks = player.currentTracks
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val f = group.getTrackFormat(i)
                val lang = f.language?.let { Play.language(it) } ?: "Track ${opts.size + 1}"
                val ch = when (f.channelCount) { 8 -> "7.1"; 6 -> "5.1"; 2 -> "2.0"; 1 -> "Mono"; else -> "" }
                val codec = shortAudioCodec(f.sampleMimeType)
                val detail = listOf(codec, ch, f.label.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
                opts += SheetOption(
                    title = lang,
                    detail = detail.ifEmpty { null },
                    selected = group.isTrackSelected(i),
                ) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                    AudioMemory.save(ctx, spec.sourceKey, f)
                    closeSheet()
                    flash("Audio: $lang")
                }
            }
        }
        openSheet("Audio", anchor, opts)
    }

    private fun openSubtitlesSheet(anchor: View) {
        val opts = mutableListOf<SheetOption>()
        val tracks = player.currentTracks
        val embeddedSelected = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        val overlayActive = subOverlay.url != null

        opts += SheetOption(
            title = "Off",
            selected = !embeddedSelected && !overlayActive,
        ) {
            subOverlay.hide()
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
            closeSheet()
            flash("Subtitles off")
        }

        // Live sync offset controls (±250 ms)
        val delayLabel = if (subtitleDelayMs == 0L) "0 ms" else String.format(Locale.US, "%+d ms", subtitleDelayMs)
        opts += SheetOption(title = "Sync earlier (-250 ms)", detail = "Current: $delayLabel") {
            subtitleDelayMs -= 250L
            openSubtitlesSheet(anchor)
        }
        opts += SheetOption(title = "Sync later (+250 ms)", detail = "Current: $delayLabel") {
            subtitleDelayMs += 250L
            openSubtitlesSheet(anchor)
        }

        // Embedded text tracks (switched without seeking via KeepTextFactory)
        var trackNum = 0
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                trackNum++
                val f = group.getTrackFormat(i)
                val lang = f.language?.let { Play.language(it) } ?: "Track $trackNum"
                val detail = listOf(
                    f.label.orEmpty(),
                    if ((f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0) "Forced" else "",
                    if ((f.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) != 0) "SDH" else "",
                ).filter { it.isNotEmpty() }.joinToString(" · ")
                opts += SheetOption(
                    title = lang,
                    detail = detail.ifEmpty { null },
                    selected = !overlayActive && group.isTrackSelected(i),
                ) {
                    subOverlay.hide()
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                    closeSheet()
                    flash("Subtitles: $lang")
                }
            }
        }

        opts += SheetOption(title = "Find subtitles…", detail = "Search add-ons") {
            closeSheet()
            activity.searchAddonSubtitles()
        }

        openSheet("Subtitles", anchor, opts)
    }

    // ---- Nerd Stats (Marquee's own 4-column StatsPanel) ----

    fun toggleStats() {
        if (statsPanel != null) closeStats() else openStats()
    }

    private fun openStats() {
        closeSheet(restoreFocus = false)
        topScrim.visibility = View.GONE
        val panel = StatsPanel(ctx, root)
        statsPanel = panel
        handler.removeCallbacks(autoHideTask)
        val task = object : Runnable {
            override fun run() {
                if (statsPanel != null) {
                    refreshStats()
                    handler.postDelayed(this, 1000L)
                }
            }
        }
        statsTick = task
        task.run()
    }

    fun closeStats() {
        statsTick?.let { handler.removeCallbacks(it) }
        statsTick = null
        statsPanel?.remove()
        statsPanel = null
        if (controlsVisible) {
            topScrim.visibility = View.VISIBLE
            btnStats.requestFocus()
            resetAutoHide()
        }
    }

    private fun refreshStats() {
        val panel = statsPanel ?: return
        sampleDownloadRate()
        sampleCpuPct()

        val vf = player.videoFormat
        val af = player.audioFormat
        val res = vf?.let {
            when {
                it.height >= 2000 || it.width >= 3500 -> "4K"
                it.height >= 1000 -> "1080p"
                it.height >= 700 -> "720p"
                else -> "${it.height}p"
            }
        } ?: "—"
        val hdr = vf?.colorInfo?.let { ci ->
            when {
                vf.sampleMimeType == androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION -> "DV"
                ci.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
                ci.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
                else -> "SDR"
            }
        } ?: "SDR"
        val vCodec = shortVideoCodec(vf?.sampleMimeType)
        val vBps = Bitrates.of(vf?.id).takeIf { it > 0 } ?: (vf?.bitrate?.toLong()?.takeIf { it > 0 } ?: 0L)
        val vRateStr = if (vBps > 0) String.format(Locale.US, "%.1f Mbps", vBps / 1_000_000.0) else "—"
        val fpsStr = vf?.frameRate?.takeIf { it > 0f }?.let { String.format(Locale.US, "%.2f fps", it) } ?: "—"
        val dropped = player.videoDecoderCounters?.droppedBufferCount ?: 0

        val picCol = StatsPanel.Column(
            label = "Picture",
            icon = R.drawable.ic_mp_picture,
            headline = "$res · $hdr",
            chips = listOf(
                StatsPanel.Chip(res, Ui.PEACH, true),
                StatsPanel.Chip(hdr, if (hdr == "SDR") Ui.MUTED else Ui.HDR, false),
                StatsPanel.Chip(vCodec, Ui.MUTED, false),
            ),
            rows = listOf(
                "Size" to (vf?.let { "${it.width} × ${it.height}" } ?: "—"),
                "Frame rate" to fpsStr,
                "Bitrate" to vRateStr,
                "Dropped" to if (dropped == 0) "none" else "$dropped frames",
            ),
            raw = listOfNotNull(vf?.sampleMimeType?.let { "video: $it (${vf.codecs ?: ""})" }),
        )

        val aCodec = shortAudioCodec(af?.sampleMimeType)
        val aCh = af?.channelCount?.let { when (it) { 8 -> "7.1"; 6 -> "5.1"; 2 -> "2.0"; 1 -> "1.0"; else -> "${it}ch" } } ?: "—"
        val aBps = Bitrates.of(af?.id).takeIf { it > 0 } ?: (af?.bitrate?.toLong()?.takeIf { it > 0 } ?: 0L)
        val toTv = TvAudioSink.live.ifEmpty { "$aCodec · $aCh" }
        val soundCol = StatsPanel.Column(
            label = "Sound",
            icon = R.drawable.ic_mp_audio,
            headline = if (TvAudioSink.live.isNotEmpty()) "Dolby Digital" else aCodec,
            chips = listOf(
                StatsPanel.Chip(aCh, Ui.PEACH, true),
                StatsPanel.Chip(if (TvAudioSink.live.isNotEmpty()) "Live AC-3" else "Direct", Ui.GO, false),
            ),
            rows = listOf(
                "From file" to "$aCodec $aCh",
                "To the TV" to toTv,
                "Bitrate" to if (aBps > 0) "${aBps / 1000} kbps" else "—",
                "Mode" to audioEnhance.preset.label,
            ),
            raw = listOfNotNull(af?.sampleMimeType?.let { "audio: $it @ ${af.sampleRate} Hz" }),
        )

        val bufSec = ((player.bufferedPosition - player.currentPosition).coerceAtLeast(0L) / 1000L).toInt()
        val targetSec = Prefs.loadAheadS
        val bufFrac = (bufSec.toFloat() / targetSec.coerceAtLeast(1)).coerceIn(0f, 1f)
        val startStr = if (firstFrameAtMs > 0L) String.format(Locale.US, "%.1f s", (firstFrameAtMs - startedAtMs) / 1000.0) else "…"
        val connCol = StatsPanel.Column(
            label = "Connection",
            icon = R.drawable.ic_mp_stats,
            headline = if (stallCount == 0) "Smooth" else "$stallCount stalls",
            headColor = if (stallCount == 0) Ui.GO else Ui.WARN,
            bar = StatsPanel.Bar(listOf(bufFrac to Ui.GO)),
            rows = listOf(
                "Buffered" to "$bufSec of $targetSec s",
                "Download" to if (dlBps > 0) String.format(Locale.US, "%.1f Mbps", dlBps / 1_000_000.0) else "0 Mbps",
                "Started in" to startStr,
                "From" to spec.provider.ifEmpty { if (spec.localCopy) Emby.serverName else "Stream" },
            ),
            raw = listOf("scrub previews: ${thumbs?.let { "${it.count} (${it.from})" } ?: "none"}"),
        )

        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val totalMb = (mi.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        val availMb = (mi.availMem / (1024L * 1024L)).coerceAtLeast(0L)
        val appMb = (Debug.getPss() / 1024L).coerceAtLeast(1L)
        val otherMb = (totalMb - availMb - appMb).coerceAtLeast(0L)
        val tvCol = StatsPanel.Column(
            label = "This TV",
            icon = R.drawable.ic_mp_speed,
            headline = "$availMb MB free",
            bar = StatsPanel.Bar(
                parts = listOf(
                    (appMb.toFloat() / totalMb) to Ui.ACCENT,
                    (otherMb.toFloat() / totalMb) to Ui.MUTED,
                ),
                legend = listOf("Marquee $appMb MB" to Ui.ACCENT, "Other" to Ui.MUTED),
            ),
            rows = listOf(
                "CPU" to "$cpuPct% of ${Runtime.getRuntime().availableProcessors()} cores",
                "Memory" to "$totalMb MB total",
            ),
            raw = listOf("device: ${Build.MODEL} (API ${Build.VERSION.SDK_INT})"),
        )

        panel.show(listOf(picCol, soundCol, connCol, tvCol))
    }

    private fun sampleDownloadRate() {
        val now = SystemClock.elapsedRealtime()
        val dt = now - lastRxTimeMs
        if (dt < 1000L) return
        val rx = TrafficStats.getUidRxBytes(Process.myUid()).coerceAtLeast(0L)
        val delta = (rx - lastRxBytes).coerceAtLeast(0L)
        dlBps = (delta * 8L * 1000L) / dt
        lastRxBytes = rx
        lastRxTimeMs = now
    }

    private fun sampleCpuPct() {
        val now = SystemClock.elapsedRealtime()
        val dt = now - lastCpuWallMs
        if (dt < 800L) return
        val ticks = readProcCpuTicks()
        val dTicks = (ticks - lastCpuTicks).coerceAtLeast(0L)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        // Linux USER_HZ is 100 ticks/sec on Android
        cpuPct = ((dTicks * 1000.0 / dt) / cores).roundToInt().coerceIn(0, 100)
        lastCpuTicks = ticks
        lastCpuWallMs = now
    }

    private fun readProcCpuTicks(): Long = try {
        val stat = File("/proc/self/stat").readText()
        val after = stat.substringAfterLast(") ").split(' ')
        (after.getOrNull(11)?.toLongOrNull() ?: 0L) + (after.getOrNull(12)?.toLongOrNull() ?: 0L)
    } catch (_: Throwable) {
        0L
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        closeStats()
        closeSheet(restoreFocus = false)
    }

    /**
     * Borderless circular icon button: bare white vector at rest, solid white circular pill +
     * dark-navy icon tint + [Ui.PILL_GROW] scale only while focused.
     */
    private class DockButton(
        context: Context,
        @DrawableRes iconRes: Int,
        var labelText: String,
    ) : ImageButton(context) {
        init {
            setImageResource(iconRes)
            scaleType = ScaleType.CENTER_INSIDE
            isFocusable = true
            isClickable = true
            contentDescription = labelText
            val pad = dp(11)
            setPadding(pad, pad, pad, pad)
            updateVisual(false)
        }

        fun setIconAndLabel(@DrawableRes iconRes: Int, label: String) {
            setImageResource(iconRes)
            labelText = label
            contentDescription = label
        }

        fun updateVisual(focused: Boolean) {
            background = if (focused) round(Color.WHITE, 23, context) else null
            imageTintList = ColorStateList.valueOf(if (focused) Ui.BG else Color.WHITE)
            val s = if (focused) Ui.PILL_GROW else 1f
            scaleX = s
            scaleY = s
        }
    }

    private companion object {
        const val AUTO_HIDE_MS = 4_500L
        const val SETTLE_MS = 1_000L

        fun formatTime(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            else String.format(Locale.US, "%d:%02d", m, s)
        }

        fun formatRuntime(ms: Long): String {
            val mins = ((ms + 30_000L) / 60_000L).coerceAtLeast(1L)
            val h = mins / 60L
            val m = mins % 60L
            return if (h > 0) "${h}h ${m}m" else "${m}m"
        }

        fun shortVideoCodec(mime: String?): String = when (mime) {
            androidx.media3.common.MimeTypes.VIDEO_H265 -> "HEVC"
            androidx.media3.common.MimeTypes.VIDEO_H264 -> "H.264"
            androidx.media3.common.MimeTypes.VIDEO_AV1 -> "AV1"
            androidx.media3.common.MimeTypes.VIDEO_VP9 -> "VP9"
            androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION -> "HEVC DV"
            else -> mime?.substringAfter('/')?.uppercase(Locale.US) ?: "—"
        }

        fun shortAudioCodec(mime: String?): String = when (mime) {
            androidx.media3.common.MimeTypes.AUDIO_E_AC3_JOC -> "DD+ Atmos"
            androidx.media3.common.MimeTypes.AUDIO_E_AC3 -> "DD+"
            androidx.media3.common.MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            androidx.media3.common.MimeTypes.AUDIO_TRUEHD -> "TrueHD"
            androidx.media3.common.MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
            androidx.media3.common.MimeTypes.AUDIO_DTS_X -> "DTS:X"
            androidx.media3.common.MimeTypes.AUDIO_DTS,
            androidx.media3.common.MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
            androidx.media3.common.MimeTypes.AUDIO_AAC -> "AAC"
            androidx.media3.common.MimeTypes.AUDIO_OPUS -> "Opus"
            androidx.media3.common.MimeTypes.AUDIO_FLAC -> "FLAC"
            else -> mime?.substringAfter('/')?.uppercase(Locale.US) ?: "—"
        }
    }
}
