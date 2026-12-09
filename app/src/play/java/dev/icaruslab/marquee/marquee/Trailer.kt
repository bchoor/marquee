package dev.icaruslab.marquee.marquee

/**
 * The Play build reads no YouTube addresses itself: every trailer opens in YouTube's own embedded
 * player (TrailerActivity), as YouTube's terms ask. The full build reads them with NewPipe instead.
 */
object Trailer {
    class Track(val url: String, val label: String)
    class Sub(val url: String, val lang: String, val label: String)
    class Streams(val video: String, val audio: String?, val label: String, val tracks: List<Track> = emptyList(), val subs: List<Sub> = emptyList())

    @Suppress("UNUSED_PARAMETER")
    suspend fun streams(ytId: String): Streams? = null

    /** Why the last lookup failed, for the log */
    @Volatile var lastError = "the Play build uses YouTube's player"
}
