package com.bchoor.marquee.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer

/**
 * Wraps a Media3 text [Renderer] to shift rendered subtitle timing dynamically by [offsetUs]
 * (negative shows subtitles earlier, positive delays them) without re-seeking playback.
 */
@OptIn(UnstableApi::class)
class SubtitleOffset(
    private val delegate: Renderer,
    private val offsetUs: () -> Long,
) : Renderer by delegate {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        val shifted = (positionUs - offsetUs()).coerceAtLeast(0L)
        delegate.render(shifted, elapsedRealtimeUs)
    }
}
