package dev.icaruslab.marquee.player

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import coil3.load
import dev.icaruslab.marquee.R
import org.json.JSONObject

/**
 * The cards that come with parts of an episode: "Skip intro / recap / credits" while one plays (pressed by itself when
 * Settings says so), and "Next episode" near the end, which counts down and plays the next one.
 *
 * From the stream: "skips" [{type, start, end}] in seconds (end null: to the end), "autoSkip" (off, intro, all),
 * "next" {title, thumbnail}, "upNext" (seconds to count, 0: no card), "upNextAsk" (ask "Still watching?" instead).
 */
class EndCards(
    private val page: Activity,
    stream: JSONObject,
    private val player: () -> ExoPlayer?,
    private val controlsUp: () -> Boolean,
    private val hideControls: () -> Unit,
    private val jumpTo: (Long) -> Unit,
    /** Close and play the next episode; true when the countdown ran out by itself */
    private val playNext: (Boolean) -> Unit,
    private val video: View,
) {
    private class Part(val kind: String, val fromMs: Long, val toMs: Long?) {
        fun endMs(length: Long) = toMs ?: length
        val label get() = when (kind) { "intro" -> "Skip intro"; "recap" -> "Skip recap"; else -> "Skip credits" }
    }

    private val ticker = Handler(Looper.getMainLooper())
    private val skip: TextView = page.findViewById(R.id.skip_button)
    private val card: View = page.findViewById(R.id.up_next)
    private val count: TextView = page.findViewById(R.id.up_next_count)

    private val parts: List<Part> = stream.optJSONArray("skips")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .filter { it.optString("type") in KINDS }
            .map { Part(it.optString("type"), (it.optDouble("start", 0.0) * 1000).toLong(), if (it.isNull("end")) null else (it.optDouble("end") * 1000).toLong()) }
    }.orEmpty()
    private val autoSkip = stream.optString("autoSkip", "off")
    private val skipped = HashSet<Part>()
    private var onScreen: Part? = null

    private val next = stream.optJSONObject("next")
    private val countFrom = if (next == null) 0 else stream.optString("upNext", "10").toIntOrNull() ?: 0
    private val ask = stream.optBoolean("upNextAsk", false)
    private var left = 0
    /** "Watch credits" was picked: no card again until the viewer goes back before the credits */
    private var dismissed = false

    val skipShowing get() = onScreen != null
    val upNextShowing get() = card.visibility == View.VISIBLE
    /** At the very end: go on to the next episode by itself */
    val goesOn get() = countFrom > 0 && !dismissed && !ask

    init {
        skip.setOnClickListener { skipNow() }
        page.findViewById<View>(R.id.up_next_play).setOnClickListener { playNext(false) }
        page.findViewById<View>(R.id.up_next_cancel).setOnClickListener { dismissed = true; closeCard() }
    }

    private val check: Runnable = Runnable { look(); ticker.postDelayed(check, CHECK_EVERY_MS) }
    private val countDown: Runnable = Runnable {
        val p = player() ?: return@Runnable
        if (!upNextShowing) return@Runnable
        if (p.isPlaying) left--
        count.text = maxOf(left, 0).toString()
        if (left <= 0) playNext(true) else ticker.postDelayed(countDown, 1000)
    }

    fun start() { ticker.removeCallbacks(check); ticker.postDelayed(check, CHECK_EVERY_MS) }
    fun stop() = ticker.removeCallbacksAndMessages(null)

    /** OK on Skip, or Skip pressed by itself: on to the end of the part */
    fun skipNow() = jumpPast(onScreen)

    private fun jumpPast(part: Part?) {
        val p = player() ?: return
        val length = p.duration.takeIf { it != C.TIME_UNSET } ?: return
        val to = part?.endMs(length) ?: return
        jumpTo(minOf(to, length))
        onScreen = null
        skip.visibility = View.GONE
        video.requestFocus()
    }

    private fun look() {
        val p = player() ?: return
        val length = p.duration.takeIf { it != C.TIME_UNSET } ?: return
        val at = p.currentPosition
        lookSkip(at, length)
        lookUpNext(at, length)
    }

    private fun lookSkip(at: Long, length: Long) {
        // the part playing now; not in its last second (a press then would skip nothing), and credits are left to Up next
        val part = parts.firstOrNull { at >= it.fromMs && at < it.endMs(length) - 1000 && !(it.kind == "credits" && countFrom > 0) }
        val byItself = part != null && part !in skipped && (autoSkip == "all" || autoSkip == "intro" && part.kind != "credits")
        if (byItself) { skipped.add(part!!); jumpPast(part); return }
        if (part === onScreen) return
        onScreen = part
        skip.visibility = if (part == null) View.GONE else View.VISIBLE
        if (part != null) {
            skip.text = part.label
            if (!controlsUp()) skip.requestFocus()
        }
    }

    private fun lookUpNext(at: Long, length: Long) {
        if (countFrom <= 0 || length < MIN_EPISODE_MS) return
        // from the credits when they're marked in the second half, else 30 s before the end
        val credits = parts.firstOrNull { it.kind == "credits" }?.fromMs?.takeIf { it in (length / 2 + 1) until length }
        val from = credits ?: (length - 30_000)
        when {
            at < from - 2000 -> { dismissed = false; closeCard() }
            at >= from && !dismissed && !upNextShowing -> openCard()
        }
    }

    private fun openCard() {
        if (controlsUp()) hideControls()
        val title = next?.optString("title").orEmpty()
        page.findViewById<TextView>(R.id.up_next_title).text = if (ask) "Still watching? Next: $title" else title
        left = countFrom
        count.text = if (ask) "?" else left.toString()
        card.visibility = View.VISIBLE
        page.findViewById<View>(R.id.up_next_play).requestFocus()
        next?.optString("thumbnail")?.takeIf { it.startsWith("https://") }?.let { page.findViewById<ImageView>(R.id.up_next_art).load(it) }
        if (!ask) ticker.postDelayed(countDown, 1000)
    }

    private fun closeCard() {
        if (!upNextShowing) return
        card.visibility = View.GONE
        ticker.removeCallbacks(countDown)
        video.requestFocus()
    }

    private companion object {
        val KINDS = setOf("intro", "recap", "credits")
        const val CHECK_EVERY_MS = 500L
        /** No Up next card on anything shorter (a trailer, a clip) */
        const val MIN_EPISODE_MS = 120_000L
    }
}
