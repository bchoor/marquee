package dev.icaruslab.marquee

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.icaruslab.marquee.marquee.LogFile
import timber.log.Timber

/**
 * Live TV's cushion (Bikram, 2026-12-06): on live, what rides out a spiky line (15, then 2, then 0 Mbps) is how far
 * behind the live edge the channel plays, not how much the buffer holds: the buffer can never run past the edge.
 * Think of a tank fed by a hose that gushes and stops: the tank is sized by the longest dry spell.
 *
 * The channel starts where its playlist says (HLS: HOLD-BACK, or 3 segments). Each stall moves the aim [STALL_STEP_MS]
 * further back (and at least as far back as the stall left it), so the next gap of that length plays through. After a
 * minute with no stall it drifts back toward the start by playing up to 3 % fast, never by a jump, and it never aims
 * more than [MAX_MS] behind.
 *
 * [tick] does it, once a second, for every live stream. How far behind the edge it is: Media3's live offset when the
 * stream gives clock times (HLS with PROGRAM-DATE-TIME, DASH), else the playlist's length minus the position (most IPTV
 * playlists, where Media3 knows no live offset). Media3's own speed control is turned off (speeds 1.0 to 1.0 in the
 * item), so the two never pull against each other: on the emulator it never reported an aim for a stream with clock times.
 */
@UnstableApi
object LiveCushion {
    /** Added to the aim on every stall (Media3's own default is 0.5 s, too little for 6 s segments) */
    const val STALL_STEP_MS = 4_000L
    /** The most it ever aims behind live */
    const val MAX_MS = 60_000L
    /** After a stall, at least this much ready before it plays again; more when the aim is further back ([rebuildMs]) */
    const val REBUILD_MS = 10_000
    /** After a stall the aim holds this long before it eases: gaps on a spiky line come again within a minute or so */
    private const val HOLD_MS = 60_000L
    /** Then it comes back toward the start by 1 s for every [EASE_EVERY_MS] without a stall */
    private const val EASE_EVERY_MS = 20_000L
    private const val FAST = 1.03f
    private const val SLOW = 0.97f

    /** A live channel's item: at most [MAX_MS] behind live, and Media3's own speed changes off ([tick] makes them) */
    /** Links found to be HLS without saying so (.m3u8): the next tune opens them as HLS straight away */
    val hlsLinks: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    fun item(url: String, hls: Boolean = false): MediaItem = MediaItem.Builder()
        .setUri(Uri.parse(url)).setMimeType(if (hls || url.substringBefore('?') in hlsLinks) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else null)
        .setLiveConfiguration(config())
        .build()

    /** Also set on every film's item: a stream that turns out to be live gets the same limits; a film ignores it */
    fun config(): MediaItem.LiveConfiguration = MediaItem.LiveConfiguration.Builder().setMaxOffsetMs(MAX_MS).setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build()

    /**
     * Whether the playing stream is live, from the stream itself (Bikram, 2026-12-06: "a generalized way ... for anything
     * that's a live video stream"): a playlist with no end (HLS without ENDLIST, a dynamic DASH manifest), or a stream with
     * no length that can't be sought (a raw .ts feed). A rerun or a film has an end, so it stays a film.
     */
    fun isLive(exo: Player): Boolean = exo.isCurrentMediaItemLive || (exo.duration == C.TIME_UNSET && !exo.isCurrentMediaItemSeekable)

    // our own way's state, for the channel playing now (main thread only)
    private var started = false
    private var baseMs = -1L
    @Volatile private var aimMs = -1L
    private var smoothSince = 0L
    private var easedAt = 0L
    private var stalled = false
    private var ticks = 0
    private var lastLogged = -1L
    // the last 4 readings of how far behind (without clock times it saws by a segment as the playlist grows), and for
    // the log, the last reading and when, to measure the speed it really plays at
    private val recent = ArrayDeque<Long>()
    private var loggedBehind = -1L
    private var loggedAt = 0L

    /** A new channel: start over */
    fun reset() { started = false; baseMs = -1L; aimMs = -1L; smoothSince = 0L; easedAt = 0L; stalled = false; ticks = 0; lastLogged = -1L; recent.clear(); loggedBehind = -1L }

    /** Whether the stream gives clock times, so Media3 knows the live offset */
    private fun clock(exo: Player) = exo.currentLiveOffset != C.TIME_UNSET

    /** How far behind the live edge it plays: Media3's live offset, or else the playlist's length minus the position */
    fun behindMs(exo: Player): Long? {
        exo.currentLiveOffset.takeIf { it != C.TIME_UNSET }?.let { return it }
        if (!exo.isCurrentMediaItemLive) return null
        val d = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return null
        return (d - exo.currentPosition).coerceAtLeast(0L)
    }

    /** Where it aims to play now, in ms behind live (grows on a stall, drifts back), or null before it knows */
    /**
     * After a stall, how much must be ready before it plays again: the aim itself (at least [REBUILD_MS], and under Load ahead). A fixed level
     * left channel 1 on the emulator playing 10.4 s behind with an aim of 11.8 s, so the next 10 s gap stalled again
     * (2026-12-06); waiting until the aim is in hand puts the cushion there at once. Read on the playback thread.
     */
    fun rebuildMs(): Long = maxOf(REBUILD_MS.toLong(), minOf(aimMs, MAX_MS))
        // never more than Load ahead lets the buffer hold, or it would wait for ever
        .coerceAtMost(StreamBuffer.maxMs - 2_000L)

    /**
     * Live's load control: Media3's own with the same settings, but after a stall it plays again only once [rebuildMs]
     * is ready. A subclass, not a `by` wrapper: Kotlin doesn't pass Media3's default methods on, and they throw.
     */
    class Load(min: Int, max: Int, start: Int, rebuild: Int, bytes: Int) : androidx.media3.exoplayer.DefaultLoadControl(
        androidx.media3.exoplayer.upstream.DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
        min, max, start, rebuild, bytes, false,
        DEFAULT_BACK_BUFFER_DURATION_MS, DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
    ) {
        override fun shouldStartPlayback(parameters: androidx.media3.exoplayer.LoadControl.Parameters): Boolean =
            if (parameters.rebuffering && aimMs >= 0) parameters.bufferedDurationUs >= rebuildMs() * 1000
            else super.shouldStartPlayback(parameters)
    }

    @Suppress("UNUSED_PARAMETER")
    fun targetMs(exo: Player): Long? = aimMs.takeIf { it >= 0 }

    /** How long it has played without a stall (0 before the first picture and while stalled): the source checks wait for 20 s */
    fun smoothMs(): Long = if (started && !stalled) android.os.SystemClock.elapsedRealtime() - smoothSince else 0L

    fun onState(exo: Player, state: Int) {
        if (state == Player.STATE_READY && !started) {
            started = true
            logKind(exo)
            behindMs(exo)?.let { baseMs = it; aimMs = it }
            smoothSince = android.os.SystemClock.elapsedRealtime()
            log(exo, ", started")
        } else if (state == Player.STATE_READY && stalled) {
            // playing again: the stall already put it further back; the aim keeps at least that, so the speed doesn't
            // spend the cushion the stall just built (emulator, 2026-12-06: easing at once left 5 s for the next 10 s gap)
            stalled = false
            behindMs(exo)?.let { aimMs = minOf(maxOf(aimMs, it), MAX_MS) }
            smoothSince = android.os.SystemClock.elapsedRealtime()
            log(exo, ", playing again")
        }
        if (state == Player.STATE_BUFFERING && exo.playWhenReady && started) {
            recent.clear()
            stalled = true
            if (aimMs >= 0) aimMs = minOf(aimMs + STALL_STEP_MS, MAX_MS)
            smoothSince = android.os.SystemClock.elapsedRealtime()
            log(exo, ", stall")
        }
    }

    /** Every second while a channel plays */
    fun tick(exo: Player) {
        if (++ticks % 5 == 0) log(exo)
        if (aimMs < 0 || exo.playbackState != Player.STATE_READY || !exo.playWhenReady) return
        recent.addLast(behindMs(exo) ?: return)
        while (recent.size > 4) recent.removeFirst()
        val behind = recent.sum() / recent.size
        val now = android.os.SystemClock.elapsedRealtime()
        if (aimMs > baseMs && now - smoothSince >= HOLD_MS && now - easedAt >= EASE_EVERY_MS) { aimMs = maxOf(baseMs, aimMs - 1_000); easedAt = now }
        val speed = exo.playbackParameters.speed
        // 1.5 s either side before it acts, and it stops once within 0.3 s, so the speed doesn't flutter
        val want = when {
            behind > aimMs + 1_500 || (speed > 1f && behind > aimMs + 300) -> FAST
            behind < aimMs - 1_500 || (speed < 1f && behind < aimMs - 300) -> SLOW
            else -> 1f
        }
        if (want != speed) exo.setPlaybackSpeed(want)
    }

    /** Debug log, one line per channel: what kind of stream it is, so we know which way is at work (host only) */
    private fun logKind(exo: Player) {
        if (!LogFile.debugLogging) return
        val host = exo.currentMediaItem?.localConfiguration?.uri?.host.orEmpty()
        val kind = when (val m = exo.currentManifest) {
            is androidx.media3.exoplayer.hls.HlsManifest -> "hls, clock times ${if (m.mediaPlaylist.hasProgramDateTime) "yes" else "no"}, segments %.1f s".format(m.mediaPlaylist.targetDurationUs / 1e6)
            null -> "no playlist (${(exo as? androidx.media3.exoplayer.ExoPlayer)?.videoFormat?.containerMimeType ?: "?"})"
            else -> m.javaClass.simpleName
        }
        Timber.tag("MarqueeLive").d("cushion kind $kind, offset from ${if (clock(exo)) "clock" else "playlist length"}, host $host")
    }

    /**
     * Debug log (no URL): the aim, where it really is, the speed it set, and with clock times the speed it really
     * played at since the last line, from how far behind it fell or caught up ("-" without, or across a stall or pause).
     */
    fun log(exo: Player, reason: String = "") {
        if (!LogFile.debugLogging) return
        val target = targetMs(exo) ?: return
        val behind = behindMs(exo) ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val playing = exo.playbackState == Player.STATE_READY && exo.playWhenReady
        val measured = if (clock(exo) && playing && loggedBehind >= 0 && now - loggedAt >= 2_000)
            "%.3f".format(1.0 - (behind - loggedBehind).toDouble() / (now - loggedAt)) else "-"
        val speed = "%.3f (measured $measured), buffered ${exo.totalBufferedDuration} ms".format(exo.playbackParameters.speed)
        loggedBehind = if (playing) behind else -1L; loggedAt = now
        val grew = if (lastLogged >= 0 && target > lastLogged + 1_000) " (grew ${target - lastLogged} ms)" else ""
        lastLogged = target
        Timber.tag("MarqueeLive").d("cushion target $target ms, behind $behind ms, speed $speed$grew$reason")
    }
}
