@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package dev.icaruslab.marquee.marquee

import androidx.media3.common.C
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder

/**
 * Matroska files that keep Info or Tracks after the first cluster (named in the SeekHead) start at once: the reader is shown
 * the front, then each such element from where the SeekHead says, then goes back to the first cluster. Media3's reader alone
 * reads the whole file to find them (a ripped episode with Tracks in its last 5 KB: 37 s, past the 20 s dead-source rule).
 * Each piece is read through [Limited], so the reader stops at its end and never runs on into the clusters out of order.
 * A file with both in front, or one that is not Matroska, passes through untouched.
 */
internal class MkvFrontFirst(private val inner: Extractor) : Extractor by inner {
    private enum class Step { PEEK, FRONT, FETCH, PASS }
    private var step = Step.PEEK
    private var plan: MkvIndex.Plan? = null
    private val todo = ArrayList<Pair<Int, Long>>()
    private var chained = false

    // the loader's first call is seek(0): the front is still to be read; any later seek is the player's, and the file is known by then
    override fun seek(position: Long, timeUs: Long) {
        if (position > 0 || step == Step.FETCH) step = Step.PASS
        inner.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (step == Step.PEEK) {
            plan = try { if (input.position == 0L) MkvIndex.plan(peek(input, 65_536)) else null } catch (err: Exception) { LogFile.failed("MkvFrontFirst.read", err); input.resetPeekPosition(); null } // why: not a readable Matroska front: the file plays through untouched
            todo += plan?.fetch.orEmpty()
            android.util.Log.i("MarqueeMkv", if (plan == null) "plan: none" else "plan: cluster at ${plan!!.clusterPos}, fetch ${todo.map { "${Integer.toHexString(it.first)}@${it.second}" }}, chain ${plan!!.chain}")
            step = if (plan == null) Step.PASS else Step.FRONT
        }
        val p = plan ?: return inner.read(input, seekPosition)
        if (step == Step.FRONT) {
            // the front only, up to the first cluster
            val r = run(input, p.clusterPos, seekPosition)
            if (r != Extractor.RESULT_END_OF_INPUT) return r
            step = Step.FETCH
        }
        while (step == Step.FETCH) {
            if (todo.isEmpty()) { android.util.Log.i("MarqueeMkv", "back to the first cluster at ${p.clusterPos}"); step = Step.PASS; seekPosition.position = p.clusterPos; return Extractor.RESULT_SEEK }
            val pos = todo[0].second
            if (pos < 0) {
                // named only through a second SeekHead: read its entries first
                if (!chained && p.chain >= 0) {
                    if (input.position != p.chain) { seekPosition.position = p.chain; return Extractor.RESULT_SEEK }
                    chained = true
                    val h = Ebml(peek(input, 16))
                    val b = if (h.head(0) && h.id == MkvIndex.SEEK_HEAD && h.size in 0..262_144L) peek(input, h.data + h.size.toInt()) else null
                    if (b != null && b.size >= h.data + h.size) {
                        val named = MkvIndex.seekEntries(b, h.data, h.data + h.size.toInt(), p.segData)
                        for (i in todo.indices) if (todo[i].second < 0) todo[i] = todo[i].first to (named[todo[i].first] ?: -1L)
                    }
                }
                if (todo[0].second < 0) todo.removeAt(0)
                continue
            }
            if (input.position != pos) { android.util.Log.i("MarqueeMkv", "seek to ${Integer.toHexString(todo[0].first)} at $pos"); seekPosition.position = pos; return Extractor.RESULT_SEEK }
            val h = Ebml(peek(input, 16))
            if (!h.head(0) || h.size < 0) { todo.removeAt(0); continue }
            val r = run(input, pos + h.data + h.size, seekPosition)
            if (r != Extractor.RESULT_END_OF_INPUT) return r
            todo.removeAt(0)
        }
        return inner.read(input, seekPosition)
    }

    /** The reader on [input] up to byte [end]: until it has read everything before it (it then answers end of input) */
    private fun run(input: ExtractorInput, end: Long, seekPosition: PositionHolder): Int {
        val part = Limited(input, end)
        while (true) {
            val r = inner.read(part, seekPosition)
            if (r != Extractor.RESULT_CONTINUE) return r
        }
    }

    private fun peek(input: ExtractorInput, n: Int): ByteArray {
        val b = ByteArray(n)
        var got = 0
        while (got < n) { val r = input.peek(b, got, n - got); if (r == C.RESULT_END_OF_INPUT) break; got += r }
        input.resetPeekPosition()
        return b.copyOf(got)
    }

    /** [real] as if the file ended at byte [end] */
    internal class Limited(private val real: ExtractorInput, private val end: Long) : ExtractorInput by real {
        private fun left() = end - real.position
        private fun peekLeft() = end - real.peekPosition

        override fun read(target: ByteArray, offset: Int, length: Int): Int =
            if (left() <= 0) C.RESULT_END_OF_INPUT else real.read(target, offset, minOf(length.toLong(), left()).toInt())
        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (length > left()) { if (allowEndOfInput && left() <= 0) return false; throw java.io.EOFException() }
            return real.readFully(target, offset, length, allowEndOfInput)
        }
        override fun readFully(target: ByteArray, offset: Int, length: Int) { readFully(target, offset, length, false) }
        override fun skip(length: Int): Int = if (left() <= 0) C.RESULT_END_OF_INPUT else real.skip(minOf(length.toLong(), left()).toInt())
        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
            if (length > left()) { if (allowEndOfInput && left() <= 0) return false; throw java.io.EOFException() }
            return real.skipFully(length, allowEndOfInput)
        }
        override fun skipFully(length: Int) { skipFully(length, false) }
        override fun peek(target: ByteArray, offset: Int, length: Int): Int =
            if (peekLeft() <= 0) C.RESULT_END_OF_INPUT else real.peek(target, offset, minOf(length.toLong(), peekLeft()).toInt())
        override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (length > peekLeft()) { if (allowEndOfInput && peekLeft() <= 0) return false; throw java.io.EOFException() }
            return real.peekFully(target, offset, length, allowEndOfInput)
        }
        override fun peekFully(target: ByteArray, offset: Int, length: Int) { peekFully(target, offset, length, false) }
        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
            if (length > peekLeft()) { if (allowEndOfInput && peekLeft() <= 0) return false; throw java.io.EOFException() }
            return real.advancePeekPosition(length, allowEndOfInput)
        }
        override fun advancePeekPosition(length: Int) { advancePeekPosition(length, false) }
    }

    companion object {
        fun wrap(f: ExtractorsFactory): ExtractorsFactory = object : ExtractorsFactory by f {
            override fun createExtractors(): Array<Extractor> = f.createExtractors().map { MkvFrontFirst(it) }.toTypedArray()
            override fun createExtractors(uri: android.net.Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
                f.createExtractors(uri, responseHeaders).map { MkvFrontFirst(it) }.toTypedArray()
        }
    }
}

/**
 * A Matroska file ends where its Segment says it does. Some carry bytes after that (padding, a poster's stamp): Media3's
 * reader goes on into them and fails the play near the end ("No valid varint length mask found"). Here the reader is
 * shown the file up to the Segment's end only. A Segment of unknown size, or a file that is not Matroska, passes through.
 */
internal class MkvSegmentEnd(private val inner: Extractor) : Extractor by inner {
    /** Where the Segment ends (-1: no limit); null until the front has been looked at */
    private var end: Long? = null

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        // the loader's first read is at the front; later seeks keep what it found
        if (end == null && input.position == 0L) end = segmentEnd(input)
        val e = end ?: -1L
        return inner.read(if (e < 0) input else MkvFrontFirst.Limited(input, e), seekPosition)
    }

    private fun segmentEnd(input: ExtractorInput): Long {
        val b = ByteArray(1024)
        var got = 0
        while (got < b.size) { val r = input.peek(b, got, b.size - got); if (r == C.RESULT_END_OF_INPUT) break; got += r }
        input.resetPeekPosition()
        val e = Ebml(b.copyOf(got))
        if (!e.head(0) || e.id != 0x1A45_DFA3 || e.size < 0) return -1
        if (!e.head((e.data + e.size).toInt()) || e.id != 0x1853_8067 || e.size < 0) return -1
        return e.data + e.size
    }

    companion object {
        fun wrap(f: ExtractorsFactory): ExtractorsFactory = object : ExtractorsFactory by f {
            override fun createExtractors(): Array<Extractor> = f.createExtractors().map { MkvSegmentEnd(it) }.toTypedArray()
            override fun createExtractors(uri: android.net.Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
                f.createExtractors(uri, responseHeaders).map { MkvSegmentEnd(it) }.toTypedArray()
        }
    }
}
