package com.notdxbi.dxbi.tv.marquee

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.MediaExtractorCompat
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.extractor.DefaultExtractorsFactory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * A one-off measurement for in-app scrub pictures (test builds only, never released): while a film plays, can this
 * TV open a second hardware video decoder, how fast does it turn keyframes into small JPEGs, and how many bytes
 * does Media3's own extractor read per keyframe. Started by `adb shell am broadcast -a com.bchoor.marquee.SCRUB_PROBE`
 * while the player is up; everything it finds goes to logcat under the tag ScrubProbe. It never logs the stream's address.
 *   C1 the hardware decoders for HEVC and H.264 and how many of each the TV says it can run at once
 *   C2 a second hardware decoder opened (or refused) at the stream's size, and the player still playing 10 s later
 *   C3 20 keyframes decoded to 320 px JPEGs, ms each
 *   C4 those 20 keyframes read through the player's own data source, bytes each
 *   C5 the whole run stops itself at 100 s
 */
@OptIn(UnstableApi::class)
object ScrubProbe {
    const val ACTION = "com.bchoor.marquee.SCRUB_PROBE"
    private const val TAG = "ScrubProbe"
    private const val KEYS = 20
    private const val STOP_MS = 100_000L
    @Volatile private var running = false

    private fun log(s: String) { Log.i(TAG, s) }

    fun start(exo: ExoPlayer, source: DataSource.Factory, uri: Uri) {
        if (running) return
        running = true
        val main = Handler(Looper.getMainLooper())
        val watch = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
                log("C2 the player started a video decoder during the probe: $decoderName")
            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) =
                log("C2 player error during the probe: ${error.errorCodeName} ${error.message}")
            override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) =
                log("C2 player video decoder error during the probe: $videoCodecError")
        }
        exo.addAnalyticsListener(watch)
        val lengthMs = exo.duration
        val f = exo.videoFormat
        log("start sdk=${Build.VERSION.SDK_INT} model=${Build.MODEL} playing=${exo.isPlaying} video=${f?.sampleMimeType} ${f?.width}x${f?.height} codecs=${f?.codecs} lengthMs=$lengthMs")
        val t0 = SystemClock.elapsedRealtime()
        thread(name = "ScrubProbe") {
            try { body(exo, main, source, uri, lengthMs, t0) } catch (t: Throwable) { log("failed: $t") } finally {
                main.post { exo.removeAnalyticsListener(watch) }
                log("C5 done in ${SystemClock.elapsedRealtime() - t0} ms")
                running = false
            }
        }
    }

    /** What the player says about itself, read on the main thread */
    private class Now(val playing: Boolean, val state: Int, val error: String?, val positionMs: Long, val dropped: Int)

    private fun now(exo: ExoPlayer, main: Handler): Now? {
        var out: Now? = null
        val done = CountDownLatch(1)
        main.post {
            try {
                val c = exo.videoDecoderCounters
                c?.ensureUpdated()
                out = Now(exo.isPlaying, exo.playbackState, exo.playerError?.errorCodeName, exo.currentPosition, c?.droppedBufferCount ?: -1)
            } catch (_: Throwable) {}
            done.countDown()
        }
        done.await(3, TimeUnit.SECONDS)
        return out
    }

    private fun hardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
        else !(info.name.startsWith("OMX.google.") || info.name.startsWith("c2.android."))

    private fun decoders(mime: String): List<MediaCodecInfo> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }

    private fun body(exo: ExoPlayer, main: Handler, source: DataSource.Factory, uri: Uri, lengthMs: Long, t0: Long) {
        fun late() = SystemClock.elapsedRealtime() - t0 > STOP_MS

        // C1
        for (mime in listOf("video/hevc", "video/avc")) for (info in decoders(mime)) {
            val caps = try { info.getCapabilitiesForType(mime) } catch (_: Exception) { null } ?: continue
            val v = caps.videoCapabilities
            val hw = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated.toString() else "${hardware(info)} (by name, api<29)"
            log("C1 $mime ${info.name} hardware=$hw maxInstances=${caps.maxSupportedInstances} max=${v?.supportedWidths?.upper}x${v?.supportedHeights?.upper}")
        }

        // The film's index, through the player's own data source
        val counted = Counting(source)
        val ex = MediaExtractorCompat(DefaultExtractorsFactory(), counted)
        var t = SystemClock.elapsedRealtime()
        ex.setDataSource(uri, 0)
        log("C4 index: ${counted.bytes.get()} bytes in ${counted.opens.get()} opens, ${SystemClock.elapsedRealtime() - t} ms")
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val tf = ex.getTrackFormat(i)
            if (tf.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")) { track = i; format = tf; break }
        }
        if (track < 0 || format == null) { log("failed: no video track"); ex.release(); return }
        ex.selectTrack(track)
        val trackMime = format.getString(MediaFormat.KEY_MIME).orEmpty()
        val w = format.getInteger(MediaFormat.KEY_WIDTH)
        val h = format.getInteger(MediaFormat.KEY_HEIGHT)
        // a Dolby Vision track is opened as the HEVC it carries
        val mime = if (trackMime == "video/dolby-vision") "video/hevc" else trackMime
        if (mime != trackMime) format.setString(MediaFormat.KEY_MIME, mime)
        log("track mime=$trackMime opened as $mime ${w}x$h")

        // C2: a second hardware decoder while the film plays
        val before = now(exo, main)
        val outW = 320
        val outH = ((320L * h / w.coerceAtLeast(1)).toInt() + 1) and 1.inv()
        var gl: GlOut? = null
        var codec: MediaCodec? = null
        try { gl = GlOut(outW, outH.coerceAtLeast(2)) } catch (e: Throwable) { log("C2 no GL surface: $e") }
        val hw = decoders(mime).filter { hardware(it) && !it.name.endsWith(".secure") }
        if (hw.isEmpty()) log("C2 refused: no hardware decoder for $mime")
        if (gl != null) for (info in hw) {
            var c: MediaCodec? = null
            try {
                c = MediaCodec.createByCodecName(info.name)
                c.configure(format, gl.surface, null, 0)
                c.start()
                codec = c
                log("C2 opened ${info.name} at ${w}x$h while playing=${before?.playing}")
                break
            } catch (e: Throwable) {
                val more = (e as? MediaCodec.CodecException)?.let { " code=${it.errorCode} transient=${it.isTransient} recoverable=${it.isRecoverable} ${it.diagnosticInfo}" }.orEmpty()
                log("C2 refused ${info.name}: $e$more")
                try { c?.release() } catch (_: Throwable) {}
            }
        }
        val openedAt = SystemClock.elapsedRealtime()
        if (codec == null) log("C3 refused (no second decoder)")

        // C3 and C4: 20 keyframes spread over the film
        val sample = ByteBuffer.allocateDirect(16 shl 20)
        val jpeg = ByteArrayOutputStream(64 shl 10)
        if (lengthMs > 0) for (i in 1..KEYS) {
            if (late()) { log("stopped at key $i: out of time"); break }
            val atUs = lengthMs * 1000 * i / (KEYS + 1)
            val b0 = counted.bytes.get()
            val o0 = counted.opens.get()
            t = SystemClock.elapsedRealtime()
            var size = -1
            var ptsUs = -1L
            var key = false
            try {
                ex.seekTo(atUs, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
                val need = ex.sampleSize
                if (need > sample.capacity()) { log("C4 key $i: sample of $need bytes skipped"); continue }
                sample.clear()
                size = ex.readSampleData(sample, 0)
                ptsUs = ex.sampleTime
                key = ex.sampleFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            } catch (e: Throwable) { log("C4 key $i read failed: $e"); continue }
            val readMs = SystemClock.elapsedRealtime() - t
            log("C4 key $i at ${atUs / 1000} ms: got ${ptsUs / 1000} ms keyframe=$key sample=$size bytes, read ${counted.bytes.get() - b0} bytes in ${counted.opens.get() - o0} opens, $readMs ms")
            val c = codec
            if (c == null || gl == null || size <= 0) continue
            t = SystemClock.elapsedRealtime()
            try {
                sample.position(0).limit(size)
                val picture = decodeOne(c, sample, size, ptsUs, gl)
                if (picture == null) { log("C3 key $i: no picture after ${SystemClock.elapsedRealtime() - t} ms"); continue }
                jpeg.reset()
                picture.compress(Bitmap.CompressFormat.JPEG, 85, jpeg)
                log("C3 key $i: decode+jpeg ${SystemClock.elapsedRealtime() - t} ms, read $readMs ms, jpeg ${jpeg.size()} bytes ${picture.width}x${picture.height}")
            } catch (e: Throwable) { log("C3 key $i failed: $e") }
        }

        // C2: the player, at least 10 s after the second decoder opened
        val wait = 10_000 - (SystemClock.elapsedRealtime() - openedAt)
        if (wait > 0 && !late()) Thread.sleep(wait)
        val after = now(exo, main)
        log("C2 ${(SystemClock.elapsedRealtime() - openedAt) / 1000} s after: playing=${after?.playing} state=${after?.state} error=${after?.error} " +
            "moved=${(after?.positionMs ?: 0) - (before?.positionMs ?: 0)} ms dropped=${before?.dropped}->${after?.dropped} second=${if (codec != null) "open" else "refused"}")
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        gl?.release()
        ex.release()
    }

    /** One keyframe in, one picture out: the keyframe, then end-of-stream so the decoder gives it up, then a flush for the next */
    private fun decodeOne(c: MediaCodec, sample: ByteBuffer, size: Int, ptsUs: Long, gl: GlOut): Bitmap? {
        val inAt = c.dequeueInputBuffer(2_000_000)
        if (inAt < 0) return null
        c.getInputBuffer(inAt)!!.apply { clear(); put(sample) }
        c.queueInputBuffer(inAt, 0, size, ptsUs, 0)
        val endAt = c.dequeueInputBuffer(2_000_000)
        if (endAt >= 0) c.queueInputBuffer(endAt, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val info = MediaCodec.BufferInfo()
        var got: Bitmap? = null
        val until = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < until) {
            val out = c.dequeueOutputBuffer(info, 100_000)
            if (out < 0) continue
            val show = info.size > 0 && got == null
            if (show) gl.expect()
            c.releaseOutputBuffer(out, show)
            if (show && gl.await(2_000)) got = gl.grab()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        c.flush()
        return got
    }

    /** Counts what the extractor reads */
    private class Counting(private val up: DataSource.Factory) : DataSource.Factory {
        val bytes = AtomicLong()
        val opens = AtomicInteger()
        override fun createDataSource(): DataSource {
            val d = up.createDataSource()
            return object : DataSource by d {
                override fun open(dataSpec: DataSpec): Long { opens.incrementAndGet(); return d.open(dataSpec) }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    d.read(buffer, offset, length).also { if (it > 0) bytes.addAndGet(it.toLong()) }
            }
        }
    }

    /** An off-screen GL surface the decoder draws into, scaled by the GPU to [w] x [h] and read back as a bitmap */
    private class GlOut(val w: Int, val h: Int) {
        private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: android.opengl.EGLContext
        private val pbuffer: android.opengl.EGLSurface
        private val texture: Int
        private val program: Int
        private val frames = HandlerThread("ScrubProbeFrames").apply { start() }
        private val lock = Object()
        private var ready = false
        private val st: SurfaceTexture
        val surface: Surface
        private val matrix = FloatArray(16)
        private val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        // x, y, u, v: v flipped so the rows read back top first
        private val quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)); position(0)
        }

        init {
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
            check(n[0] > 0) { "no EGL config" }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) { "eglMakeCurrent" }
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texture = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec4 aPos; attribute vec4 aTex; uniform mat4 uTex; varying vec2 vTex; void main() { gl_Position = aPos; vTex = (uTex * aTex).xy; }"))
            GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER,
                "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 vTex; uniform samplerExternalOES sTex; void main() { gl_FragColor = texture2D(sTex, vTex); }"))
            GLES20.glLinkProgram(program)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] == GLES20.GL_TRUE) { "GL program: " + GLES20.glGetProgramInfoLog(program) }
            st = SurfaceTexture(texture)
            st.setOnFrameAvailableListener({ synchronized(lock) { ready = true; lock.notifyAll() } }, Handler(frames.looper))
            surface = Surface(st)
        }

        private fun shader(type: Int, code: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, code)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == GLES20.GL_TRUE) { "GL shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }

        fun expect() { synchronized(lock) { ready = false } }

        fun await(ms: Long): Boolean {
            val until = SystemClock.elapsedRealtime() + ms
            synchronized(lock) {
                while (!ready) {
                    val left = until - SystemClock.elapsedRealtime()
                    if (left <= 0) return false
                    lock.wait(left)
                }
            }
            return true
        }

        fun grab(): Bitmap {
            st.updateTexImage()
            st.getTransformMatrix(matrix)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUseProgram(program)
            val pos = GLES20.glGetAttribLocation(program, "aPos")
            val tex = GLES20.glGetAttribLocation(program, "aTex")
            quad.position(0)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(pos)
            quad.position(2)
            GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(tex)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, matrix, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTex"), 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            pixels.position(0)
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            pixels.position(0)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(pixels) }
        }

        fun release() {
            try { surface.release(); st.release() } catch (_: Throwable) {}
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, context)
            frames.quitSafely()
        }
    }
}
