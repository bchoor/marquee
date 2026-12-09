package dev.icaruslab.marquee.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max


/**
 * Sound modes for decoded 16-bit sound: "Dialogue boost" lifts the centre channel and the voice band and evens the
 * level out; "Night mode" does more of both, so loud scenes stay quiet and speech stays clear. Sound passed through to
 * an AV receiver (Dolby, DTS bitstreams) never reaches this: only the receiver could change it.
 *
 * Per sample: weight the channels, split off the lows with a one-pole low-pass and turn them down, add a band-pass
 * around speech, then a feed-forward gain computer on the RMS level of the whole frame.
 */
@OptIn(UnstableApi::class)
class VoiceLift : BaseAudioProcessor() {
    /** [centre]/[sides]: gain for the centre and surround channels of 5.1/7.1; [lows]: what stays of the lows;
     *  [voice]: how much of the speech band is added; above [kneeDb] the level is divided by [squeeze]; [lift]: gain after */
    class Mode(val label: String, val centre: Float, val sides: Float, val lows: Float, val voice: Float, val kneeDb: Float, val squeeze: Float, val lift: Float)

    companion object {
        val MODES = listOf(
            Mode("Normal", 1f, 1f, 1f, 0f, 0f, 1f, 1f),
            Mode("Dialogue boost", 1.7f, 0.7f, 0.7f, 0.6f, -26f, 3f, 1.4f),
            Mode("Night mode", 1.7f, 0.63f, 0.5f, 0.5f, -42f, 8f, 2.4f),
        )
        private const val LOW_HZ = 200.0
        private const val VOICE_LOW_HZ = 1200.0
        private const val VOICE_HIGH_HZ = 4000.0
    }

    @Volatile var mode: Mode = MODES[0]
        set(m) {
            field = m
            // debug builds: the sound mode picked, for the emulator checks (PR 355 C6)
            if (dev.icaruslab.marquee.marquee.LogFile.debugLogging) timber.log.Timber.tag("MarqueeSound").d("sound mode ${m.label}")
        }

    // one-pole filter coefficients for this sample rate, and their state per channel
    private var aLow = 0f
    private var aVoiceLow = 0f
    private var aVoiceHigh = 0f
    private var low = FloatArray(0)
    private var bandLow = FloatArray(0)
    private var bandHigh = FloatArray(0)
    // the level follower: fast up, slow down
    private var meanSquare = 0f
    private var rise = 0f
    private var fall = 0f

    private fun pole(hz: Double, rate: Int) = (1.0 - exp(-2.0 * Math.PI * hz / rate)).toFloat()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        val rate = inputAudioFormat.sampleRate
        val n = inputAudioFormat.channelCount
        aLow = pole(LOW_HZ, rate)
        aVoiceLow = pole(VOICE_LOW_HZ, rate)
        aVoiceHigh = pole(VOICE_HIGH_HZ, rate)
        low = FloatArray(n); bandLow = FloatArray(n); bandHigh = FloatArray(n)
        rise = exp(-1.0 / (rate * 0.005)).toFloat()
        fall = exp(-1.0 / (rate * 0.15)).toFloat()
        return inputAudioFormat
    }

    override fun onReset() {
        low.fill(0f); bandLow.fill(0f); bandHigh.fill(0f); meanSquare = 0f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val m = mode
        if (m === MODES[0]) { out.put(inputBuffer).flip(); return }
        val n = inputAudioFormat.channelCount
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val frame = FloatArray(n)
        val kneeSquare = Math.pow(10.0, m.kneeDb / 10.0).toFloat()
        val slope = 1f - 1f / m.squeeze
        while (input.remaining() >= n * 2) {
            var energy = 0f
            for (c in 0 until n) {
                var x = input.short / 32768f
                // 5.1 and 7.1 are laid out FL FR C LFE, then the surrounds
                if (n >= 6) { if (c == 2) x *= m.centre else if (c >= 4) x *= m.sides }
                low[c] += aLow * (x - low[c])
                bandLow[c] += aVoiceLow * (x - bandLow[c])
                bandHigh[c] += aVoiceHigh * (x - bandHigh[c])
                val y = x - (1f - m.lows) * low[c] + m.voice * (bandHigh[c] - bandLow[c])
                frame[c] = y
                energy += y * y
            }
            energy /= n
            meanSquare = if (energy > meanSquare) rise * meanSquare + (1 - rise) * energy else fall * meanSquare + (1 - fall) * energy
            // above the knee the level grows 1/squeeze as fast: gain = (level / knee)^-(1 - 1/squeeze), on power, halved
            val gain = m.lift * if (meanSquare > kneeSquare) Math.pow((meanSquare / kneeSquare).toDouble(), -slope / 2.0).toFloat() else 1f
            for (c in 0 until n) out.putShort((max(-1f, minOf(1f, frame[c] * gain)) * 32767f).toInt().toShort())
        }
        out.flip()
    }

}
