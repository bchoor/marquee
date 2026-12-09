package dev.icaruslab.marquee.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer

/** A text renderer that draws its cues [shiftUs] behind the clock: positive shows subtitles later */
@OptIn(UnstableApi::class)
class SubtitleDelay(text: Renderer, private val shiftUs: () -> Long) : ForwardingRenderer(text) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = super.render(positionUs - shiftUs(), elapsedRealtimeUs)
}
