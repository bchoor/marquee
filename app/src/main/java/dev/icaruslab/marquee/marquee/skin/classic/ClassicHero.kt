// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.classic

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil3.load
import dev.icaruslab.marquee.marquee.*
import dev.icaruslab.marquee.marquee.skin.HeroPart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The hero on every browse page (Home, Search, Discover): the focused title's art top right, fading
 * into the page, and on the left its logo (or name), one meta line, a two-line plot and who is in
 * it. Every line keeps its height, so the rows under it never move.
 */
class ClassicHero(private val act: AppCompatActivity, private val tmdbScore: Boolean = false) : HeroPart {
    private val backdrop = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    /** The art, for the frame's top right corner */
    override val art: FrameLayout = FrameLayout(act).apply {
        addView(backdrop, match())
        // the mock-up's fades: navy at the left edge to clear by 55%, and navy at the bottom to clear by 45%
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.22f, 0.55f)) }, match())
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, Color.TRANSPARENT), floatArrayOf(0f, 0.45f)) }, match())
    }
    private val name = act.label("", 34f, bold = true).apply { letterSpacing = 0.18f; isAllCaps = true }
    private val logo = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
    private val meta = MetaLine(act)
    private val plot = act.label("", 14f, lines = 2, reserve = true).apply { setLineSpacing(0f, 1.15f) }
    /** Who's in it, where the key hints were (Bikram, 2026-12-06: the keys are intuitive, the line is precious) */
    private val people = act.label("", 12f, Ui.MUTED, lines = 1, reserve = true)

    override val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val head = FrameLayout(act)
        head.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        head.addView(logo, FrameLayout.LayoutParams(act.dp(230), act.dp(64), Gravity.BOTTOM or Gravity.START))
        addView(head, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), act.dp(64)))
        addView(meta.view, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(6) })
        addView(plot, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(6) })
        addView(people, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(7) })
    }

    private var shown: String? = null
    private var job: Job? = null

    override fun clear(hint: String) {
        shown = null
        job?.cancel()
        name.text = hint
        logo.visibility = View.INVISIBLE
        name.visibility = View.VISIBLE
        meta.set(emptyList())
        plot.text = ""
        people.text = ""
        backdrop.setImageDrawable(null)
    }

    /** What the card knows shows at once; runtime, rating and plot come from its details after a short rest */
    override fun show(item: Item) {
        // a person's talk-show appearances are several episodes of one show: same id, own videoId
        val key = item.id + "|" + item.videoId
        if (shown == key) return
        shown = key
        job?.cancel()
        people.text = ""
        name.text = item.name
        name.visibility = View.VISIBLE
        logo.visibility = View.INVISIBLE
        val id = item.id.substringBefore(':')
        if (id.startsWith("tt")) logo.load("https://images.metahub.space/logo/medium/$id/img") {
            listener(onSuccess = { _, _ -> if (shown == key) { logo.visibility = View.VISIBLE; name.visibility = View.INVISIBLE } })
        }
        if (item.type == Live.TYPE) { showLive(item); return }
        backdrop.load(backdropFor(item))
        plot.text = item.description
        if (item.type == Collections.TYPE) { showCollection(item); return }
        val scoreName = if (tmdbScore) "TMDB" else "IMDb"
        // an episode card: "S2 E5 · Breakage" leads the meta line, and the episode's own plot and TMDB score replace the show's
        val tag = Session.episodeTag(item)
        val season = item.videoId.split(':').let { if (it.size >= 3) it[it.size - 2].toIntOrNull() else null }
        val number = item.videoId.split(':').lastOrNull()?.toIntOrNull()
        var epName = if (tag.isEmpty()) "" else Session.episodeName(item)
        var epScore = ""
        fun lead() = if (tag.isEmpty()) emptyList() else listOf(listOf(tag, epName).filter { it.isNotEmpty() }.joinToString(" · "))
        meta.set(lead() + MetaLine.of(Session.yearOf(item), "", "", if (tag.isEmpty()) item.rating else epScore, if (tag.isEmpty()) item else null, if (tag.isEmpty()) scoreName else "TMDB") + (if (tag.isEmpty()) item.subtitle else ""))
        job = act.lifecycleScope.launch {
            delay(250)
            val m = Session.meta(item.type, item.id) ?: return@launch
            if (shown != key) return@launch
            var epPlot = ""
            if (tag.isNotEmpty() && season != null && number != null) {
                val v = m.optJSONArray("videos").objects().firstOrNull { v -> v.optString("id") == item.videoId ||
                    (v.optInt("season", -1) == season && (v.optInt("episode", -1) == number || v.optInt("number", -1) == number)) }
                if (v != null) {
                    if (epName.isEmpty()) epName = v.optString("name").ifEmpty { v.optString("title") }.takeIf { it != "null" }.orEmpty()
                    epPlot = v.optString("overview").ifEmpty { v.optString("description") }.takeIf { it != "null" }.orEmpty()
                }
                val t = try { Tmdb.season(item.id.substringBefore(':'), season)[number] } catch (_: Exception) { null }
                if (t != null) { epScore = t.score; if (epPlot.isEmpty()) epPlot = t.overview }
                if (shown != key) return@launch
                if (epPlot.isNotEmpty()) plot.text = epPlot
            }
            // the card's own note (the episode, "Coming") stays after the details arrive
            var lang = ""
            fun paint() {
                meta.set(lead() + MetaLine.of(m.optString("releaseInfo", m.optString("year")).takeIf { it != "null" }.orEmpty().ifEmpty { Session.yearOf(item) },
                    m.optString("runtime").takeIf { it != "null" }.orEmpty(), "",
                    if (tag.isNotEmpty()) epScore else if (tmdbScore) item.rating else m.optString("imdbRating").takeIf { it.isNotEmpty() && it != "null" } ?: item.rating,
                    if (tag.isEmpty()) item else null, if (tag.isEmpty()) scoreName else "TMDB") + (if (tag.isEmpty()) item.subtitle else ""), genres = MetaLine.genres(m), language = lang)
            }
            paint()
            people.text = peopleLine(m)
            if (plot.text.isNullOrEmpty()) m.optString("description").takeIf { it.isNotEmpty() && it != "null" }?.let { plot.text = it }
            // the original language comes from TMDB (cached): the line is drawn again with it, same height
            lang = Tmdb.language(id, item.type)
            if (lang.isNotEmpty() && shown == key) paint()
        }
    }

    /** A Live TV channel: its group and what's on now (when the guide has it); OK plays it */
    private fun showLive(item: Item) {
        backdrop.setImageDrawable(null)
        val now = Live.byId(item.id)?.let { Epg.nowNext(it.tvg).first }
        meta.set(listOfNotNull(item.subtitle.ifEmpty { null }, now?.let { "Now: ${it.title}" }))
        plot.text = now?.sub.orEmpty()
    }

    /** A collection: how many films, their years, and how far you are */
    private fun showCollection(item: Item) {
        meta.set(emptyList())
        job = act.lifecycleScope.launch {
            val films = Collections.films(item.id)
            if (shown != item.id + "|" + item.videoId || films.isEmpty()) return@launch
            val s = Collections.standing(films)
            meta.set(listOf("${s.total} films", Collections.years(films)))
            if (plot.text.isNullOrEmpty()) plot.text = Collections.known(item.id)?.description.orEmpty()
            people.text = bold("Films", films.joinToString(" · ") { it.title })
        }
    }

    /** "Starring A, B, C · Director D" from a title's details (a show: its cast, and its director when known) */
    private fun peopleLine(m: org.json.JSONObject): CharSequence {
        fun names(key: String, n: Int) = m.optJSONArray(key).strings().filter { it.isNotBlank() }.take(n).joinToString(", ")
        val cast = names("cast", 3)
        val dir = names("director", 1)
        return SpannableStringBuilder().apply {
            if (cast.isNotEmpty()) append(bold("Starring", cast))
            if (dir.isNotEmpty()) { if (isNotEmpty()) append("  ·  "); append(bold("Director", dir)) }
        }
    }

    /** "Starring" in white bold, the names muted, as on the title pages */
    private fun bold(head: String, rest: String): CharSequence = if (rest.isEmpty()) "" else SpannableStringBuilder(head).apply {
        setSpan(ForegroundColorSpan(Ui.TEXT), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        append(" ").append(rest)
    }
}

