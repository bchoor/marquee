package dev.icaruslab.marquee.player

import androidx.media3.common.PlaybackException

/** A playback error in a few plain words, for the message the viewer sees when a source fails */
fun troubleWords(e: PlaybackException): String = when (e.errorCode) {
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "the server refused it"
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "the connection failed"
    // the app bundles no software decoders, so DTS and TrueHD (common in BluRay rips) play only where the TV decodes them
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "its file format isn't supported"
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> CANT_DECODE
    else -> e.errorCodeName.substringAfter("ERROR_CODE_").replace('_', ' ').lowercase()
}

private const val CANT_DECODE = "this TV can't decode its video or audio format (DTS and TrueHD audio often can't play: pick a release with AAC, AC3 or DD+ audio)"
