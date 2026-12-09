package dev.icaruslab.marquee.player

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import dev.icaruslab.marquee.TvAudioSink

/**
 * Which decoders the player uses, and what sits between them and the screen and speakers:
 * - DTS and TrueHD skip the TV's own decoder (MediaTek's gives stereo only) and go to FFmpeg, which keeps every channel.
 * - Every subtitle renderer is wrapped in [SubtitleDelay], so Subtitle style → Timing moves the lines.
 * - Sound runs through [lift] (Dialogue boost, Night mode) on 16-bit samples, then [TvAudioSink].
 */
@OptIn(UnstableApi::class)
class Decoders(context: Context, private val lift: VoiceLift, private val subtitleShiftUs: () -> Long, private val audioShiftUs: () -> Long = { 0L }) : DefaultRenderersFactory(context) {

    init {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
        setMediaCodecSelector { mime, secure, tunneling ->
            if (mime in SOFTWARE_ONLY) emptyList() else MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
        }
    }

    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
        val plain = ArrayList<Renderer>()
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, plain)
        for (r in plain) out.add(SubtitleDelay(r, subtitleShiftUs))
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        val sink = DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(lift))
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .build()
        return TvAudioSink(sink, audioShiftUs)
    }

    private companion object {
        val SOFTWARE_ONLY = setOf(MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_X, MimeTypes.AUDIO_TRUEHD)
    }
}
