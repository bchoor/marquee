package com.bchoor.marquee.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time 16-bit PCM audio enhancement processor using standard Audio EQ Cookbook biquads and
 * an envelope compressor for late-night listening and clearer speech.
 */
@OptIn(UnstableApi::class)
class AudioEnhance : BaseAudioProcessor() {
    enum class Preset(val label: String) {
        OFF("Off"),
        DIALOGUE("Dialogue boost"),
        NIGHT("Night mode"),
    }

    @Volatile
    var preset: Preset = Preset.OFF

    private var channels = 0
    private var sampleRate = 48_000

    // Two cascaded biquad stages per channel: low-shelf (200 Hz) + presence peaking (2.5 kHz)
    private var lowCoeff = BiquadCoeff.IDENTITY
    private var midCoeff = BiquadCoeff.IDENTITY
    private var lowZ1 = FloatArray(0)
    private var lowZ2 = FloatArray(0)
    private var midZ1 = FloatArray(0)
    private var midZ2 = FloatArray(0)
    private var env = 0f
    private var builtFor: Preset? = null

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount <= 0) {
            return AudioFormat.NOT_SET
        }
        channels = inputAudioFormat.channelCount
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        lowZ1 = FloatArray(channels)
        lowZ2 = FloatArray(channels)
        midZ1 = FloatArray(channels)
        midZ2 = FloatArray(channels)
        env = 0f
        builtFor = null
        return inputAudioFormat
    }

    override fun onFlush() {
        lowZ1.fill(0f)
        lowZ2.fill(0f)
        midZ1.fill(0f)
        midZ2.fill(0f)
        env = 0f
    }

    override fun onReset() {
        channels = 0
        lowZ1 = FloatArray(0)
        lowZ2 = FloatArray(0)
        midZ1 = FloatArray(0)
        midZ2 = FloatArray(0)
        env = 0f
        builtFor = null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val active = preset
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val out = replaceOutputBuffer(remaining)
        if (active == Preset.OFF || channels <= 0) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        if (builtFor != active) {
            rebuildFilters(active)
            builtFor = active
        }

        val night = active == Preset.NIGHT
        val attack = 1f - kotlin.math.exp(-1f / (0.008f * sampleRate))
        val release = 1f - kotlin.math.exp(-1f / (0.180f * sampleRate))
        val threshold = if (night) 0.14f else 0.30f
        val ratio = if (night) 4.5f else 2.2f
        val makeup = if (night) 1.55f else 1.18f

        val frames = remaining / (channels * 2)
        for (f in 0 until frames) {
            var peak = 0f
            val basePos = inputBuffer.position()

            // First pass over frame channels to measure instantaneous peak for linked compression
            for (c in 0 until channels) {
                val s = inputBuffer.getShort(basePos + c * 2) / 32768f
                val a = abs(s)
                if (a > peak) peak = a
            }
            val coef = if (peak > env) attack else release
            env += coef * (peak - env)

            val compGain = if (env > threshold) {
                val over = env / threshold
                val reduced = over.pow(1f / ratio - 1f)
                reduced * makeup
            } else {
                makeup
            }

            for (c in 0 until channels) {
                val raw = inputBuffer.short / 32768f
                // Slight center-channel boost on 5.1/7.1 layouts where channel index 2 is FC
                val chBoost = if (channels >= 6 && c == 2) 1.22f else 1f
                val y1 = biquadStep(raw * chBoost, lowCoeff, lowZ1, lowZ2, c)
                val y2 = biquadStep(y1, midCoeff, midZ1, midZ2, c)
                val shaped = softLimit(y2 * compGain)
                val pcm = (shaped * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                out.putShort(pcm)
            }
        }
        out.flip()
    }

    private fun rebuildFilters(active: Preset) {
        val sr = sampleRate.toDouble()
        when (active) {
            Preset.DIALOGUE -> {
                lowCoeff = lowShelf(sr, freqHz = 180.0, gainDb = -3.0)
                midCoeff = peakingEq(sr, freqHz = 2500.0, q = 1.0, gainDb = 4.5)
            }
            Preset.NIGHT -> {
                lowCoeff = lowShelf(sr, freqHz = 200.0, gainDb = -6.0)
                midCoeff = peakingEq(sr, freqHz = 2400.0, q = 0.9, gainDb = 3.5)
            }
            Preset.OFF -> {
                lowCoeff = BiquadCoeff.IDENTITY
                midCoeff = BiquadCoeff.IDENTITY
            }
        }
    }

    private fun biquadStep(x: Float, k: BiquadCoeff, z1: FloatArray, z2: FloatArray, ch: Int): Float {
        val y = k.b0 * x + z1[ch]
        z1[ch] = k.b1 * x - k.a1 * y + z2[ch]
        z2[ch] = k.b2 * x - k.a2 * y
        return y
    }

    private fun softLimit(x: Float): Float {
        val a = abs(x)
        if (a <= 0.85f) return x
        val excess = (a - 0.85f) / 0.15f
        val compressed = 0.85f + 0.14f * (excess / (1f + excess))
        return if (x >= 0f) compressed else -compressed
    }

    private data class BiquadCoeff(val b0: Float, val b1: Float, val b2: Float, val a1: Float, val a2: Float) {
        companion object {
            val IDENTITY = BiquadCoeff(1f, 0f, 0f, 0f, 0f)
        }
    }

    private companion object {
        fun lowShelf(sr: Double, freqHz: Double, gainDb: Double): BiquadCoeff {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sr
            val cosW = cos(w0)
            val sinW = sin(w0)
            val alpha = sinW / 2.0 * sqrt(2.0)
            val twoSqrtA = 2.0 * sqrt(a) * alpha

            val b0 = a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtA)
            val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW)
            val b2 = a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtA)
            val a0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtA
            val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW)
            val a2 = (a + 1.0) + (a - 1.0) * cosW - twoSqrtA
            return BiquadCoeff((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }

        fun peakingEq(sr: Double, freqHz: Double, q: Double, gainDb: Double): BiquadCoeff {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sr
            val cosW = cos(w0)
            val alpha = sin(w0) / (2.0 * q)

            val b0 = 1.0 + alpha * a
            val b1 = -2.0 * cosW
            val b2 = 1.0 - alpha * a
            val a0 = 1.0 + alpha / a
            val a1 = -2.0 * cosW
            val a2 = 1.0 - alpha / a
            return BiquadCoeff((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(), (a1 / a0).toFloat(), (a2 / a0).toFloat())
        }
    }
}
