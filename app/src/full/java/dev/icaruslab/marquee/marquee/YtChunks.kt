package dev.icaruslab.marquee.marquee

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Reads a YouTube trailer's picture and sound in 2 MB pieces (Bikram, 2026-11-26: trailers played a
 * few seconds, then buffered for 20+). YouTube sends the start of an open-ended request fast and then
 * slows it to a trickle; a request with a `range` of its own is sent at full speed. Each piece is
 * asked for when the last one is read, so the player sees one file as before. Every other address
 * goes straight through.
 */
@OptIn(UnstableApi::class)
class YtChunks(private val upstream: DataSource.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = Source(upstream.createDataSource())

    private class Source(private val up: DataSource) : DataSource {
        private var spec: DataSpec? = null
        private var uri: Uri? = null
        private var chunked = false
        private var opened = false
        private var pos = 0L
        private var end = 0L
        private var left = 0L

        override fun addTransferListener(transferListener: TransferListener) = up.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            val u = dataSpec.uri
            val clen = u.getQueryParameter("clen")?.toLongOrNull()
            chunked = u.host.orEmpty().endsWith("googlevideo.com") && clen != null && u.getQueryParameter("range") == null
            uri = u
            if (!chunked) { opened = true; return up.open(dataSpec) }
            spec = dataSpec
            pos = dataSpec.position
            end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) pos + dataSpec.length else clen!!
            if (pos >= end) return 0
            piece()
            return end - pos
        }

        private fun piece() {
            val last = minOf(end, pos + CHUNK) - 1
            val s = spec!!
            val u = s.uri.buildUpon().appendQueryParameter("range", "$pos-$last").build()
            up.open(s.buildUpon().setUri(u).setPosition(0).setLength(C.LENGTH_UNSET.toLong()).build())
            opened = true
            left = last - pos + 1
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!chunked) return up.read(buffer, offset, length)
            if (length == 0) return 0
            if (pos >= end) return C.RESULT_END_OF_INPUT
            if (left == 0L) { up.close(); opened = false; piece() }
            val n = up.read(buffer, offset, minOf(length.toLong(), left).toInt())
            if (n == C.RESULT_END_OF_INPUT) throw IOException("YouTube ended a piece early")
            pos += n
            left -= n
            return n
        }

        override fun getUri(): Uri? = if (chunked) uri else up.uri
        override fun getResponseHeaders(): Map<String, List<String>> = up.responseHeaders
        override fun close() { if (opened) up.close(); opened = false }
    }

    private companion object { const val CHUNK = 2L * 1024 * 1024 }
}
