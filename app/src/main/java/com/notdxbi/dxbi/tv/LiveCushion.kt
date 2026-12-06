package com.notdxbi.dxbi.tv

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import com.notdxbi.dxbi.tv.marquee.LogFile
import timber.log.Timber

/**
 * Live TV's cushion (Bikram, 2026-12-06): on live, what rides out a spiky line (15, then 2, then 0 Mbps) is how far
 * behind the live edge the channel plays, not how much the buffer holds: the buffer can never run past the edge.
 * Think of a tank fed by a hose that gushes and stops: the tank is sized by the longest dry spell.
 *
 * The channel starts where its playlist says (HLS: HOLD-BACK, or 3 segments). Each stall moves the aim [STALL_STEP_MS]
 * further back, so the next gap of that length plays through. On a steady line it drifts back toward the start by
 * playing up to 3 % fast, never by a jump, and it never aims more than [MAX_MS] behind.
 *
 * Two ways, the same rule:
 * - the stream gives clock times (HLS with PROGRAM-DATE-TIME, DASH): Media3's own speed control does it, set up here;
 * - it doesn't (most IPTV playlists): Media3 has no live offset and does nothing, so [tick] does it itself, measuring
 *   how far behind the edge it is as the playlist's length minus the position.
 */
@UnstableApi
object LiveCushion {
    /** Added to the aim on every stall (Media3's own default is 0.5 s, too little for 6 s segments) */
    const val STALL_STEP_MS = 4_000L
    /** The most it ever aims behind live */
    const val MAX_MS = 60_000L
    /** After a stall, seconds ready before it plays again (Media3 caps this at half the distance behind live) */
    const val REBUILD_MS = 10_000
    /** Our own way: the aim comes back toward the start by 1 s for every [EASE_EVERY_MS] without a stall */
    private const val EASE_EVERY_MS = 20_000L
    private const val FAST = 1.03f
    private const val SLOW = 0.97f

    @Volatile private var control: DefaultLivePlaybackSpeedControl? = null

    fun speedControl(): DefaultLivePlaybackSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
        .setTargetLiveOffsetIncrementOnRebufferMs(STALL_STEP_MS)
        .setFallbackMinPlaybackSpeed(SLOW)
        .setFallbackMaxPlaybackSpeed(FAST)
        .build().also { control = it }

    /** A live channel's item: its distance behind live is capped at [MAX_MS] */
    fun item(url: String): MediaItem = MediaItem.Builder()
        .setUri(Uri.parse(url))
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMaxOffsetMs(MAX_MS).build())
        .build()

    // our own way's state, for the channel playing now (main thread only)
    private var started = false
    private var baseMs = -1L
    private var aimMs = -1L
    private var smoothSince = 0L
    private var ticks = 0
    private var lastLogged = -1L
    // our own way: the last 4 readings of how far behind (it saws by a segment as the playlist grows), and for the
    // log, the last reading and when, to measure the speed Media3 plays at (it doesn't report its own adjustments)
    private val recent = ArrayDeque<Long>()
    private var loggedBehind = -1L
    private var loggedAt = 0L

    /** A new channel: start over */
    fun reset() { started = false; baseMs = -1L; aimMs = -1L; smoothSince = 0L; ticks = 0; lastLogged = -1L; recent.clear(); loggedBehind = -1L }

    /** Whether Media3 knows the live offset (the stream gives clock times), so its speed control is the one at work */
    private fun media3(exo: Player) = exo.currentLiveOffset != C.TIME_UNSET

    /** How far behind the live edge it plays: Media3's live offset, or else the playlist's length minus the position */
    fun behindMs(exo: Player): Long? {
        exo.currentLiveOffset.takeIf { it != C.TIME_UNSET }?.let { return it }
        if (!exo.isCurrentMediaItemLive) return null
        val d = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return null
        return (d - exo.currentPosition).coerceAtLeast(0L)
    }

    /** Where it aims to play now, in ms behind live (grows on a stall, drifts back), or null before it knows */
    fun targetMs(exo: Player): Long? =
        if (media3(exo)) control?.targetLiveOffsetUs?.takeIf { it != C.TIME_UNSET }?.let { it / 1000 } else aimMs.takeIf { it >= 0 }

    fun onState(exo: Player, state: Int) {
        if (state == Player.STATE_READY && !started) {
            started = true
            logKind(exo)
            if (!media3(exo)) behindMs(exo)?.let { baseMs = it; aimMs = it }
            smoothSince = android.os.SystemClock.elapsedRealtime()
            log(exo, ", started")
        }
        if (state == Player.STATE_BUFFERING && exo.playWhenReady && started) {
            recent.clear()
            if (!media3(exo) && aimMs >= 0) aimMs = minOf(aimMs + STALL_STEP_MS, MAX_MS)
            smoothSince = android.os.SystemClock.elapsedRealtime()
            log(exo, ", stall")
        }
    }

    /** Every second while a channel plays */
    fun tick(exo: Player) {
        if (++ticks % 5 == 0) log(exo)
        if (media3(exo) || aimMs < 0 || exo.playbackState != Player.STATE_READY || !exo.playWhenReady) return
        recent.addLast(behindMs(exo) ?: return)
        while (recent.size > 4) recent.removeFirst()
        val behind = recent.sum() / recent.size
        val now = android.os.SystemClock.elapsedRealtime()
        if (aimMs > baseMs && now - smoothSince >= EASE_EVERY_MS) { aimMs = maxOf(baseMs, aimMs - 1_000); smoothSince = now }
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
        Timber.tag("MarqueeLive").d("cushion kind $kind, ${if (media3(exo)) "media3" else "own"} control, host $host")
    }

    /**
     * Debug log: the aim, where it really is, and the speed (no URL). Our own way: the speed it set. Media3's: measured,
     * from how far behind it fell or caught up since the last line while playing ("-" across a stall or pause).
     */
    fun log(exo: Player, reason: String = "") {
        if (!LogFile.debugLogging) return
        val target = targetMs(exo) ?: return
        val behind = behindMs(exo) ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val playing = exo.playbackState == Player.STATE_READY && exo.playWhenReady
        val speed = when {
            !media3(exo) -> "%.3f".format(exo.playbackParameters.speed)
            playing && loggedBehind >= 0 && now - loggedAt >= 2_000 -> "%.3f".format(1.0 - (behind - loggedBehind).toDouble() / (now - loggedAt))
            else -> "-"
        }
        loggedBehind = if (playing) behind else -1L; loggedAt = now
        val grew = if (lastLogged >= 0 && target > lastLogged + 1_000) " (grew ${target - lastLogged} ms)" else ""
        lastLogged = target
        Timber.tag("MarqueeLive").d("cushion target $target ms, behind $behind ms, speed $speed$grew$reason")
    }
}
