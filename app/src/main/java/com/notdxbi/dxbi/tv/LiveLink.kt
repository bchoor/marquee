package com.notdxbi.dxbi.tv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData

/**
 * Live TV's connection as it feels on a spiky line (Bikram, 2026-12-06: "if I need 8 megabits ... it's coming at like
 * 15 megabits and then 2 megabits and then 0 megabits"). On live the buffer can't run past the live edge, so its size
 * says little; what matters is whether pieces come in faster than they play, and the longest wait with nothing coming.
 * - Delivery: for each piece of video (an HLS segment), seconds of video over seconds it took to come. 2.0x = twice
 *   real time. The middle (median) of the last 10, and the worst.
 * - Longest gap: the longest run of whole seconds, in the last 2 minutes, when the player was waiting on a load and
 *   (almost) nothing arrived.
 * - What the stream needs: the pieces' bytes over the seconds they hold, when the player doesn't know its bitrate.
 * - The last 30 s of what arrived, a second at a time, for the sparkline.
 * Fed by the player's load events and a once-a-second count of the app's received bytes, all on the main thread.
 */
@UnstableApi
class LiveLink {
    private class Piece(val at: Long, val ratio: Float, val bytes: Long, val mediaMs: Long)
    private val pieces = ArrayDeque<Piece>()
    private val gaps = ArrayDeque<Pair<Long, Int>>()
    private val perSecond = ArrayDeque<Long>()
    private var open = 0
    private var quiet = 0
    private var lastRx = -1L

    val listener = object : AnalyticsListener {
        override fun onLoadStarted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) { open++ }
        override fun onLoadCanceled(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) { open = (open - 1).coerceAtLeast(0) }
        override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, error: java.io.IOException, wasCanceled: Boolean) { open = (open - 1).coerceAtLeast(0) }
        override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
            open = (open - 1).coerceAtLeast(0)
            if (mediaLoadData.dataType != C.DATA_TYPE_MEDIA || loadEventInfo.loadDurationMs <= 0) return
            val start = mediaLoadData.mediaStartTimeMs; val end = mediaLoadData.mediaEndTimeMs
            if (start == C.TIME_UNSET || end == C.TIME_UNSET || end <= start) return
            pieces.addLast(Piece(android.os.SystemClock.elapsedRealtime(), (end - start).toFloat() / loadEventInfo.loadDurationMs, loadEventInfo.bytesLoaded, end - start))
            while (pieces.size > 10) pieces.removeFirst()
        }
    }

    /** Once a second: the app's received bytes so far (TrafficStats) */
    fun tick(rxBytes: Long) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastRx >= 0) {
            val got = (rxBytes - lastRx).coerceAtLeast(0)
            perSecond.addLast(got * 8)
            while (perSecond.size > 30) perSecond.removeFirst()
            // waiting on a load and under 2 KB came: a second of gap
            if (open > 0 && got < 2_048) quiet++ else { if (quiet > 0) gaps.addLast(now to quiet); quiet = 0 }
        }
        lastRx = rxBytes
        while (gaps.isNotEmpty() && now - gaps.first().first > 120_000) gaps.removeFirst()
    }

    /** The middle of the last 10 pieces' delivery (x real time), or null before any */
    fun median(): Float? = pieces.map { it.ratio }.sorted().takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
    fun worst(): Float? = pieces.minOfOrNull { it.ratio }
    /**
     * What the stream needs, bits a second, measured from the last 10 pieces: their bytes over the seconds of video
     * they hold (sound included). For HLS live, where the player's own bitrate is often unknown (no master playlist).
     */
    fun neededBits(): Long? {
        val ms = pieces.sumOf { it.mediaMs }.takeIf { it > 0 } ?: return null
        return pieces.sumOf { it.bytes } * 8 * 1000 / ms
    }
    /** Seconds, the longest gap in the last 2 minutes (one still going counts) */
    fun longestGapS(): Int = maxOf(gaps.maxOfOrNull { it.second } ?: 0, quiet)

    /**
     * Slow: pieces come slower than they play (the middle of the last 10 under 1.0x), so it will run dry whatever the
     * cushion. Spiky: fast enough overall, but some pieces came slower than real time or a gap of 2 s or more. Smooth:
     * neither. Buffering: none of those, but it is waiting for data now.
     */
    fun verdict(buffering: Boolean): String {
        val m = median()
        return when {
            m != null && m < 1f -> "Slow"
            buffering -> "Buffering"
            (worst() ?: 1f) < 1f || longestGapS() >= 2 -> "Spiky"
            else -> "Smooth"
        }
    }

    /** The last 30 s, one block a second, scaled to the most that came in a second */
    fun sparkline(): String {
        val top = perSecond.maxOrNull()?.takeIf { it > 0 } ?: return ""
        val blocks = "▁▂▃▄▅▆▇█"
        return perSecond.joinToString("") { b -> if (b == 0L) "·" else blocks[((b * 7) / top).toInt().coerceIn(0, 7)].toString() }
    }
    fun peakBits(): Long = perSecond.maxOrNull() ?: 0L
}
