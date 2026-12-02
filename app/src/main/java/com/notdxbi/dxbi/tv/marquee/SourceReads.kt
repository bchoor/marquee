package com.notdxbi.dxbi.tv.marquee

import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The one place every read of a film goes through, so playback and scrub pictures never fight over the source
 * (Bikram, 2026-12-01: a server making pictures on its own connections clogged the link when the film was moved).
 * - [playback] is the player's own way in: never held back.
 * - [scrub] is the picture maker's: one read at a time, and only while playback has what it needs ([clear]).
 *   The moment playback needs the line ([hold]: a seek, a stall, the buffer running low) the read in flight is
 *   cut ([cut]) and nothing more starts until [free].
 */
@OptIn(UnstableApi::class)
class SourceReads(
    /** The player's data source */
    val playback: DataSource.Factory,
    /** The same source for the maker, on connections of its own */
    scrubUp: DataSource.Factory,
    /** Cuts the maker's read in flight (cancels its calls, closes its idle connection); safe from any thread */
    private val cut: () -> Unit,
    /** Ends the maker's connections for good (the player closed) */
    private val shut: () -> Unit = {},
) {
    @Volatile var clear = false
        private set
    @Volatile private var heldAt = 0L
    @Volatile private var closed = false
    private val lock = Object()

    /** Bytes the maker read, and how many times it opened the source */
    val scrubBytes = AtomicLong()
    val scrubOpens = AtomicInteger()

    /** Counts every hold: a read that began before a hold and ended after it is a cut read, even if the line is clear again */
    val holds = AtomicInteger()

    /** The source answered a range request with the whole file: no pictures can be made from it */
    @Volatile var noRanges = false
        private set

    /** Thrown to the maker when playback took the line back */
    class Held(val afterMs: Long) : IOException("playback needs the line")

    /** Playback needs the line: [why] is for the log */
    fun hold(why: String) {
        if (!clear) return
        clear = false
        holds.incrementAndGet()
        heldAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "held: $why")
        cut()
    }

    /** Playback has what it needs again */
    fun free(why: String) {
        if (clear || closed) return
        Log.i(TAG, "free: $why")
        synchronized(lock) { clear = true; lock.notifyAll() }
    }

    fun close() {
        closed = true
        clear = false
        cut()
        shut()
        synchronized(lock) { lock.notifyAll() }
    }

    /** Waits until the maker may read; false when the player closed */
    fun await(): Boolean {
        synchronized(lock) { while (!clear && !closed) lock.wait(1_000) }
        return !closed
    }

    private fun held() = Held(SystemClock.elapsedRealtime() - heldAt)

    val scrub: DataSource.Factory = DataSource.Factory {
        val d = scrubUp.createDataSource()
        object : DataSource by d {
            override fun open(dataSpec: DataSpec): Long {
                if (!clear) throw held()
                scrubOpens.incrementAndGet()
                // (for the emulator test: `setprop log.tag.ScrubMaker DEBUG`; where in the file, never its address)
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "read ${dataSpec.position}+${dataSpec.length}")
                val length = try { d.open(dataSpec) } catch (e: IOException) { if (!clear) throw held(); throw e }
                // a hold that came while the request was being made: the answer is dropped at once
                if (!clear) { try { d.close() } catch (_: IOException) {}; throw held() }
                // a server that ignores Range sends the whole file from its start: reading a spot would read everything before it
                if (dataSpec.position > 0 && d.responseHeaders.keys.none { it.equals("Content-Range", ignoreCase = true) }) {
                    noRanges = true
                    try { d.close() } catch (_: IOException) {}
                    throw IOException("the source does not serve ranges")
                }
                return length
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (!clear) throw held()
                val n = try { d.read(buffer, offset, length) } catch (e: IOException) { if (!clear) throw held(); throw e }
                if (n > 0) scrubBytes.addAndGet(n.toLong())
                return n
            }
        }
    }

    companion object { const val TAG = "ScrubMaker" }
}
