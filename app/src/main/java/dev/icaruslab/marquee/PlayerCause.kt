package dev.icaruslab.marquee

import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer

/**
 * Why playback failed, for the log: where it was, what kind of source, and the chain of causes, with the load that
 * failed. A cause's message is taken only from the network and codec classes, which carry no title, and the report
 * hides the addresses in it.
 */
@OptIn(UnstableApi::class)
object PlayerCause {
    fun line(error: PlaybackException, exo: ExoPlayer, upNext: Boolean): String {
        val item = exo.currentMediaItem?.localConfiguration
        val subtitles = item?.subtitleConfigurations.orEmpty().map { it.uri }
        val causes = generateSequence(error.cause) { it.cause }.take(6).map { one(it, subtitles) }.joinToString(" < ")
        val length = exo.duration.takeIf { it > 0 }?.let { "${it / 1000}s" } ?: "unknown length"
        val source = when (item?.let { Util.inferContentTypeForUriAndMimeType(it.uri, it.mimeType) }) {
            androidx.media3.common.C.CONTENT_TYPE_HLS -> "HLS"
            androidx.media3.common.C.CONTENT_TYPE_DASH -> "DASH"
            else -> exo.videoFormat?.containerMimeType ?: "file"
        }
        return "player cause: ${error.errorCodeName} at ${exo.currentPosition / 1000}s of $length, " +
            "buffered to ${exo.bufferedPosition / 1000}s, source $source, up next card ${if (upNext) "showing" else "hidden"}; " +
            causes.ifEmpty { "no cause given" }
    }

    private fun one(cause: Throwable, subtitles: List<Uri>): String {
        val detail = when (cause) {
            is HttpDataSource.InvalidResponseCodeException -> "HTTP ${cause.responseCode}, ${load(cause.dataSpec, subtitles)}"
            is HttpDataSource.HttpDataSourceException -> "while ${step(cause.type)}, ${load(cause.dataSpec, subtitles)}"
            is ErrnoException -> OsConstants.errnoName(cause.errno)
            is android.media.MediaCodec.CodecException -> cause.diagnosticInfo
            else -> cause.message?.takeIf { SAFE.any(cause.javaClass.name::startsWith) }?.take(100)
        }
        return cause.javaClass.simpleName + (detail?.let { " ($it)" } ?: "")
    }

    private val SAFE = listOf("java.net.", "javax.net.ssl.", "java.io.EOFException")

    private fun load(spec: DataSpec, subtitles: List<Uri>) =
        "${if (spec.uri in subtitles) "subtitle" else "media"} load at byte ${spec.position}, length ${spec.length.takeIf { it >= 0 } ?: "open"}"

    private fun step(type: Int) = when (type) {
        HttpDataSource.HttpDataSourceException.TYPE_OPEN -> "opening"
        HttpDataSource.HttpDataSourceException.TYPE_CLOSE -> "closing"
        else -> "reading"
    }
}
