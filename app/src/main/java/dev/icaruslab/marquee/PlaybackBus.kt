package dev.icaruslab.marquee

import org.json.JSONObject
import timber.log.Timber

/**
 * Between the player page and the rest of the app (Play). The stream that is playing and the way it closed live here,
 * not in a page: Android may rebuild a page while a video plays, and the rebuilt page reads them back from here.
 */
object PlaybackBus {
    /** What the app hears from the player */
    interface Listener {
        fun onProgress(positionMs: Long, durationMs: Long, paused: Boolean) // where playback is, reported as it plays
        fun onClosed() // read takePendingClose() for how
        /** Left on purpose (Home, the TV turned off), so not a failure to recover from */
        fun onLeft() {}
        /** The source showed its first picture: it plays */
        fun onFirstFrame() {}
        /** The last source tried is dead and none other is tried by itself */
        fun onDeadFinal() {}
    }

    @Volatile var listener: Listener? = null
    /** The open player page, if any */
    @Volatile var player: PlayerActivity? = null
    /** The stream handed to the player (JSON), while it plays */
    @Volatile var activePlayback: String? = null
        private set
    @Volatile private var closing: String? = null

    fun started(stream: String) {
        activePlayback = stream
        closing = null
    }

    /**
     * The player closed at [positionMs] of [durationMs]. [next]: go on to the next episode (by itself when [auto]);
     * [dead]: this source is dead, Play marks it and tries another from here; [switch]: a source picked in the Sources
     * panel starts from here.
     */
    fun closed(positionMs: Long, durationMs: Long, ended: Boolean, error: String?, next: Boolean = false, auto: Boolean = false, dead: Boolean = false, switch: Boolean = false) {
        val stream = runCatching { JSONObject(activePlayback ?: "{}") }.getOrElse { JSONObject() }
        // the persistent log (LogFile.kt), release builds too; an error can carry a link, so only its host is kept
        Timber.tag("MarqueeLog").i("playback stop at ${positionMs / 1000}s of ${durationMs / 1000}s" + if (ended) " ended" else "")
        error?.let { e ->
            Timber.tag("MarqueeLog").w("player error: " + e.replace(LINK) { it.groupValues[1] }.take(200))
            dev.icaruslab.marquee.marquee.Diagnostics.problem(dev.icaruslab.marquee.marquee.Diagnostics.Kind.PLAYER, e)
        }
        closing = JSONObject().apply {
            put("timeMs", positionMs); put("durationMs", durationMs)
            put("ended", ended); put("next", next); put("auto", auto); put("dead", dead); put("switch", switch)
            put("error", error ?: JSONObject.NULL)
            put("hash", stream.optString("hash")); put("videoId", stream.optString("videoId"))
        }.toString()
        activePlayback = null
        listener?.onClosed()
    }

    /** Home or the TV turned off while playing */
    fun left() { listener?.onLeft() }

    /** How the last playback closed (JSON), once */
    @Synchronized fun takePendingClose(): String? = closing.also { closing = null }

    private val LINK = Regex("https?://([^/\\s]+)\\S*")
}
