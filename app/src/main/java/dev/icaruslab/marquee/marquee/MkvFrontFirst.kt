@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package dev.icaruslab.marquee.marquee

import androidx.media3.common.C
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder

/**
 * Matroska files that keep Info or Tracks after the first Cluster (named in the SeekHead) start at once: the reader is shown
 * each such element from where the SeekHead says, then goes back to the first Cluster. Media3's reader alone reads the whole
 * file to find them (a ripped episode with Tracks in its last 5 KB: 37 s, past the 20 s dead-source rule).
 * A file with both in front, or one that is not Matroska, passes through untouched.
 */
internal class MkvFrontFirst(private val inner: Extractor) : Extractor by inner {
    private enum class Step { PEEK, FRONT, FETCH, READ, PASS }
    private var step = Step.PEEK
    private var plan: MkvIndex.Plan? = null
    private val todo = ArrayList<Pair<Int, Long>>()
    private var chained = false
    private var until = 0L

    // the loader's first call is seek(0): the front is still to be read; any later seek is the player's, and the file is known by then
    override fun seek(position: Long, timeUs: Long) {
        if (position > 0 || step == Step.FETCH || step == Step.READ) step = Step.PASS
        inner.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (step == Step.PEEK) {
            plan = try { if (input.position == 0L) MkvIndex.plan(peek(input, 65_536)) else null } catch (_: Exception) { input.resetPeekPosition(); null }
            todo += plan?.fetch.orEmpty()
            android.util.Log.i("MarqueeMkv", if (plan == null) "plan: none" else "plan: cluster at ${plan!!.clusterPos}, fetch ${todo.map { "${Integer.toHexString(it.first)}@${it.second}" }}, chain ${plan!!.chain}")
            step = if (plan == null) Step.PASS else Step.FRONT
        }
        val p = plan
        when (step) {
            Step.FRONT -> if (input.position < p!!.clusterPos) return inner.read(input, seekPosition) else step = Step.FETCH
            Step.READ -> {
                // at the element's end, one more read closes it (its end is announced to the output)
                val closing = input.position >= until
                val r = inner.read(input, seekPosition)
                if (!closing) return r
                todo.removeAt(0)
                step = Step.FETCH
                return if (r == Extractor.RESULT_END_OF_INPUT) Extractor.RESULT_CONTINUE else r
            }
            else -> {}
        }
        if (step == Step.FETCH) {
            if (todo.isEmpty()) { android.util.Log.i("MarqueeMkv", "back to the first cluster at ${p!!.clusterPos}"); step = Step.PASS; seekPosition.position = p!!.clusterPos; return Extractor.RESULT_SEEK }
            val (_, pos) = todo[0]
            if (pos < 0) {
                // named only through a second SeekHead: read its entries first
                if (!chained && p!!.chain >= 0) {
                    if (input.position != p.chain) { seekPosition.position = p.chain; return Extractor.RESULT_SEEK }
                    chained = true
                    val h = Ebml(peek(input, 16))
                    if (!h.head(0) || h.id != MkvIndex.SEEK_HEAD || h.size !in 0..262_144L) { giveUp(p); return seekBack(p, seekPosition) }
                    val b = peek(input, h.data + h.size.toInt())
                    if (b.size < h.data + h.size) { giveUp(p); return seekBack(p, seekPosition) }
                    val named = MkvIndex.seekEntries(b, h.data, h.data + h.size.toInt(), p.segData)
                    for (i in todo.indices) if (todo[i].second < 0) todo[i] = todo[i].first to (named[todo[i].first] ?: -1L)
                }
                if (todo[0].second < 0) { todo.removeAt(0); return read(input, seekPosition) }
                return read(input, seekPosition)
            }
            if (input.position != pos) { android.util.Log.i("MarqueeMkv", "seek to ${Integer.toHexString(todo[0].first)} at $pos"); seekPosition.position = pos; return Extractor.RESULT_SEEK }
            val h = Ebml(peek(input, 16))
            if (!h.head(0) || h.size < 0) { todo.removeAt(0); return read(input, seekPosition) }
            until = pos + h.data + h.size
            step = Step.READ
            return inner.read(input, seekPosition)
        }
        return inner.read(input, seekPosition)
    }

    private fun giveUp(p: MkvIndex.Plan) { todo.clear(); chained = true }
    private fun seekBack(p: MkvIndex.Plan, h: PositionHolder): Int { step = Step.PASS; h.position = p.clusterPos; return Extractor.RESULT_SEEK }

    private fun peek(input: ExtractorInput, n: Int): ByteArray {
        val b = ByteArray(n)
        var got = 0
        while (got < n) { val r = input.peek(b, got, n - got); if (r == C.RESULT_END_OF_INPUT) break; got += r }
        input.resetPeekPosition()
        return b.copyOf(got)
    }

    companion object {
        fun wrap(f: ExtractorsFactory): ExtractorsFactory = object : ExtractorsFactory by f {
            override fun createExtractors(): Array<Extractor> = f.createExtractors().map { MkvFrontFirst(it) }.toTypedArray()
            override fun createExtractors(uri: android.net.Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
                f.createExtractors(uri, responseHeaders).map { MkvFrontFirst(it) }.toTypedArray()
        }
    }
}
