// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import dev.icaruslab.marquee.marquee.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What a hero shows for the focused title, the same in every skin. [show] paints what the card knows at once,
 * then reads the title's details (cached, off the main thread) after a short rest and paints again. A newer
 * [show] or [clear] stops the read. Skins only draw the [Facts] they are given.
 */
class HeroFacts(private val act: AppCompatActivity, private val tmdbScore: Boolean, private val paint: (Facts) -> Unit) {
    /**
     * [key]: the title (a new key is a new title); [logo]: its logo picture, or "" (draw [name]); [backdrop]: its art,
     * or "" (none); [parts]: the meta line ("2015", "141 min", "IMDb 8.0"), [lead] the first in white; [genres] up to 3;
     * [language]: the original language's full name ("Hindi"), "" when unknown; [people]: "Starring … · Director …";
     * [episode]: "S2 E5 · Breakage" for an episode card, else ""; [details]: the title's details are in.
     */
    data class Facts(val key: String, val name: String, val logo: String = "", val backdrop: String = "",
                     val parts: List<String> = emptyList(), val lead: Boolean = true, val genres: List<String> = emptyList(),
                     val language: String = "", val plot: String = "", val people: CharSequence = "", val episode: String = "",
                     val type: String = "", val details: Boolean = false)

    private var shown: String? = null
    private var job: Job? = null

    fun clear() { shown = null; job?.cancel() }

    fun show(item: Item) {
        // a person's talk-show appearances are several episodes of one show: same id, own videoId
        val key = item.id + "|" + item.videoId
        if (shown == key) return
        shown = key
        job?.cancel()
        val id = item.id.substringBefore(':')
        val logo = if (id.startsWith("tt")) "https://images.metahub.space/logo/medium/$id/img" else ""
        val base = Facts(key, item.name, logo, backdropFor(item), plot = item.description, type = item.type)
        if (item.type == Live.TYPE) { live(item, base); return }
        if (item.type == Collections.TYPE) { collection(item, base); return }
        val scoreName = if (tmdbScore) "TMDB" else "IMDb"
        // an episode card: "S2 E5 · Breakage" leads the meta line, and the episode's own plot and TMDB score replace the show's
        val tag = Session.episodeTag(item)
        val season = item.videoId.split(':').let { if (it.size >= 3) it[it.size - 2].toIntOrNull() else null }
        val number = item.videoId.split(':').lastOrNull()?.toIntOrNull()
        var epName = if (tag.isEmpty()) "" else Session.episodeName(item)
        var epScore = ""
        fun episode() = if (tag.isEmpty()) "" else listOf(tag, epName).filter { it.isNotEmpty() }.joinToString(" · ")
        fun lead() = episode().let { if (it.isEmpty()) listOfNotNull(kindWord(item.type)) else listOf(it) }
        paint(base.copy(parts = lead() + MetaLine.of(Session.yearOf(item), "", "", if (tag.isEmpty()) item.rating else epScore,
            if (tag.isEmpty()) item else null, if (tag.isEmpty()) scoreName else "TMDB") + (if (tag.isEmpty()) item.subtitle else ""), episode = episode()))
        job = act.lifecycleScope.launch {
            delay(250)
            val m = Session.meta(item.type, item.id) ?: return@launch
            if (shown != key) return@launch
            var plot = item.description
            if (tag.isNotEmpty() && season != null && number != null) {
                var epPlot = ""
                val v = m.optJSONArray("videos").objects().firstOrNull { v -> v.optString("id") == item.videoId ||
                    (v.optInt("season", -1) == season && (v.optInt("episode", -1) == number || v.optInt("number", -1) == number)) }
                if (v != null) {
                    if (epName.isEmpty()) epName = v.optString("name").ifEmpty { v.optString("title") }.takeIf { it != "null" }.orEmpty()
                    epPlot = v.optString("overview").ifEmpty { v.optString("description") }.takeIf { it != "null" }.orEmpty()
                }
                val t = try { Tmdb.season(id, season)[number] } catch (err: Exception) { LogFile.failed("HeroFacts.lead", err); null } // why: no answer leaves this part out; the screen shows what it has
                if (t != null) { epScore = t.score; if (epPlot.isEmpty()) epPlot = t.overview }
                if (shown != key) return@launch
                if (epPlot.isNotEmpty()) plot = epPlot
            }
            if (plot.isEmpty()) plot = m.optString("description").takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
            // the card's own note (the episode, "Coming") stays after the details arrive
            // a show's years say whether it still runs: the source leaves the end open ("2022–") while it does
            val years = m.optString("releaseInfo", m.optString("year")).takeIf { it != "null" }.orEmpty().trim().ifEmpty { Session.yearOf(item) }
            val span = if (item.type != "series" || tag.isNotEmpty() || !years.contains('–') && !years.contains('-')) years
                else years + if (years.endsWith("–") || years.endsWith("-")) " · Still running" else " · Ended"
            fun facts(lang: String) = base.copy(parts = lead() + MetaLine.of(span,
                m.optString("runtime").takeIf { it != "null" }.orEmpty(), "",
                if (tag.isNotEmpty()) epScore else if (tmdbScore) item.rating else m.optString("imdbRating").takeIf { it.isNotEmpty() && it != "null" } ?: item.rating,
                if (tag.isEmpty()) item else null, if (tag.isEmpty()) scoreName else "TMDB") + (if (tag.isEmpty()) item.subtitle else ""),
                genres = MetaLine.genres(m), language = lang, plot = plot, people = peopleLine(m), episode = episode(), details = true)
            paint(facts(""))
            // the original language comes from TMDB (cached): painted again with it
            val lang = Tmdb.language(id, item.type)
            if (lang.isNotEmpty() && shown == key) paint(facts(lang))
        }
    }

    /** A Live TV channel: its group and what's on now (when the guide has it); no art */
    private fun live(item: Item, base: Facts) {
        val channel = Live.byId(item.id)
        val now = channel?.let { Epg.nowNext(it.tvg).first }
        paint(base.copy(backdrop = "", parts = listOfNotNull(channel?.group?.ifEmpty { null }, now?.let { "Now: ${it.title}" }), plot = now?.sub.orEmpty()))
    }

    /** A collection: how many films, their years, and their names */
    private fun collection(item: Item, base: Facts) {
        paint(base)
        job = act.lifecycleScope.launch {
            val films = Collections.films(item.id)
            if (shown != base.key || films.isEmpty()) return@launch
            val s = Collections.standing(films)
            paint(base.copy(parts = listOf(Collections.count(s.total), Collections.years(films)),
                plot = base.plot.ifEmpty { Collections.known(item.id)?.description.orEmpty() },
                people = bold("Films", films.joinToString(" · ") { it.title }), details = true))
        }
    }

    companion object {
        /** "Starring A, B, C · Director D" from a title's details (a show: its cast, and its director when known) */
        fun peopleLine(m: org.json.JSONObject): CharSequence {
            fun names(key: String, n: Int) = m.optJSONArray(key).strings().filter { it.isNotBlank() }.take(n).joinToString(", ")
            val cast = names("cast", 3)
            val dir = names("director", 1)
            return SpannableStringBuilder().apply {
                if (cast.isNotEmpty()) append(bold("Starring", cast))
                if (dir.isNotEmpty()) { if (isNotEmpty()) append("  ·  "); append(bold("Director", dir)) }
            }
        }

        /** "Starring" in white bold, the names muted, as on the title pages */
        fun bold(head: String, rest: String): CharSequence = if (rest.isEmpty()) "" else SpannableStringBuilder(head).apply {
            setSpan(ForegroundColorSpan(Ui.TEXT), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(" ").append(rest)
        }
    }
}
