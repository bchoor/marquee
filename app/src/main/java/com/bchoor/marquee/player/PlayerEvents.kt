package com.bchoor.marquee.player

/**
 * Process-wide playback lifecycle callbacks between the player Activity and Marquee's
 * orchestration layer (progress persistence, Trakt heartbeats, dead-source fallback).
 */
object PlayerEvents {
    interface Listener {
        fun onFirstFrame() {}
        fun onProgress(positionMs: Long, durationMs: Long, paused: Boolean) {}
        fun onDeadFinal() {}
        fun onClosed(reason: String, positionMs: Long, durationMs: Long) {}
    }

    @Volatile
    var listener: Listener? = null

    fun emitFirstFrame() {
        listener?.onFirstFrame()
    }

    fun emitProgress(positionMs: Long, durationMs: Long, paused: Boolean) {
        listener?.onProgress(positionMs, durationMs, paused)
    }

    fun emitDeadFinal() {
        listener?.onDeadFinal()
    }

    fun emitClosed(reason: String, positionMs: Long, durationMs: Long) {
        listener?.onClosed(reason, positionMs, durationMs)
    }
}
