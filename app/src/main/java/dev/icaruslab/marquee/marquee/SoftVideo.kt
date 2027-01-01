package dev.icaruslab.marquee.marquee

import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import java.nio.ByteBuffer

/**
 * Our FFmpeg's H.264 and HEVC decoders (native/ffmpeg/vdec_jni.c), one keyframe at a time, for scrub pictures on a TV
 * whose own video decoders cannot make them ([ScrubMaker]). Playback never uses it.
 */
@OptIn(UnstableApi::class)
object SoftVideo {
    val available: Boolean by lazy { FfmpegLibrary.isAvailable() }

    /** A decoder for HEVC ([hevc]) or H.264; 0 when it cannot be opened */
    external fun open(hevc: Boolean): Long

    /** Draws the keyframe in [data] (Annex B, parameter sets first) [w] x [h] into [surface]: its transfer, or -1 */
    external fun decode(handle: Long, data: ByteBuffer, size: Int, surface: Surface, w: Int, h: Int): Int

    external fun close(handle: Long)
}
