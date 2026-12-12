// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.icaruslab.marquee.marquee.*

/**
 * The Spotlight card's words: what the remote's title is, the same items in the same order everywhere (docs/design.md).
 *   NAME
 *   2024 · 166 min · IMDb 8.4
 *   [HINDI] [Sci-Fi] [Adventure]        (the language only when it is not the viewer's own)
 *   the story ...
 *   Starring A, B, C · Director D
 * It draws [HeroFacts.Facts], so every screen fills it the same way. [Size.ROW] sits beside a poster in a row of
 * posters (Search, a person's page); [Size.LIST] is the taller one in a vertical list (Similar titles, Collections).
 */
class Spotlight(private val ctx: Context, size: Size) {
    enum class Size(val nameSp: Float, val metaSp: Float, val storySp: Float, val storyLines: Int, val peopleLines: Int) {
        ROW(16f, 11.5f, 12f, 3, 2),
        LIST(22f, 14f, 14f, 6, 2),
    }

    private val name = ctx.label("", size.nameSp, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val facts = MetaLine(ctx, size.metaSp, fullLanguage = true)
    private val chips = MetaLine(ctx, size.metaSp, fullLanguage = true)
    private val story = ctx.label("", size.storySp, Ui.TEXT, lines = size.storyLines).apply { setLineSpacing(0f, 1.1f) }
    // Starring on one line, Director on the next: each cut short on its own, so a long cast never hides the director
    private val people = List(size.peopleLines) { ctx.label("", size.storySp - 1f, Ui.MUTED) }

    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        fun lp(top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(top) }
        addView(name, lp(0))
        addView(facts.view, lp(1))
        addView(chips.view, lp(3))
        addView(story, lp(4))
        people.forEachIndexed { i, v -> addView(v, lp(if (i == 0) 4 else 1)) }
    }

    /** What is known of the title now: its name at once, the rest as its details arrive */
    fun paint(f: HeroFacts.Facts) {
        name.text = f.name
        facts.set(f.parts, lead = f.lead)
        chips.set(emptyList(), genres = f.genres, language = f.language)
        story.text = f.plot
        val parts = split(f.people)
        people.forEachIndexed { i, v -> v.text = parts.getOrNull(i) ?: ""; v.visibility = if (i < parts.size) View.VISIBLE else View.GONE }
    }

    fun clear() {
        name.text = ""; facts.set(emptyList()); chips.set(emptyList()); story.text = ""; people.forEach { it.text = ""; it.visibility = View.GONE }
    }

    /** "Starring … · Director …" in its parts, each keeping its own colours */
    private fun split(all: CharSequence): List<CharSequence> {
        val out = ArrayList<CharSequence>()
        var from = 0
        while (from < all.length) {
            val at = all.indexOf("  ·  ", from).let { if (it < 0) all.length else it }
            out += all.subSequence(from, at)
            from = at + 5
        }
        return out
    }

    /** The name scrolls once when it is longer than the card */
    fun focused(on: Boolean) = name.scrollOnce(on)
}
