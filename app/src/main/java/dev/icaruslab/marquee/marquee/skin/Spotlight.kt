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
class Spotlight(private val ctx: Context, private val size: Size) {
    enum class Size(val nameSp: Float, val metaSp: Float, val storySp: Float, val storyLines: Int, val peopleLines: Int) {
        ROW(16f, 11.5f, 12f, 3, 2),
        LIST(22f, 12f, 14f, 6, 2),
    }

    val name = ctx.label("", size.nameSp, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    /** A tag by the name ("IN LIBRARY"), filled by the list that shows the card */
    val tag = android.widget.FrameLayout(ctx)
    /** What the title is ("Film", "Show"), when a list mixes them */
    val kind = ctx.label("", size.metaSp, Ui.MUTED)
    private val facts = MetaLine(ctx, size.metaSp, fullLanguage = true)
    private val chips = MetaLine(ctx, size.metaSp, fullLanguage = true)
    val story = ctx.label("", size.storySp, Ui.TEXT, lines = size.storyLines).apply { setLineSpacing(0f, 1.1f) }
    // Starring on one line, Director on the next: each cut short on its own, so a long cast never hides the director
    val people = List(size.peopleLines) { ctx.label("", size.storySp - 1f, Ui.MUTED) }

    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        fun lp(top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(top) }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        head.addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { weight = 0f })
        head.addView(this@Spotlight.tag, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ctx.dp(8) })
        addView(head, lp(0))
        kind.visibility = View.GONE
        addView(kind, lp(2))
        addView(facts.view, lp(1))
        addView(chips.view, lp(3))
        addView(story, lp(4))
        people.forEachIndexed { i, v -> addView(v, lp(if (i == 0) 4 else 1)) }
    }

    /** What is known of the title now: its name at once, the rest as its details arrive. [kindText]: "Film" or "Show" */
    fun paint(f: HeroFacts.Facts, kindText: CharSequence = "") {
        if (name.text.toString() != f.name) name.text = f.name
        kind.text = kindText
        kind.visibility = if (kindText.isEmpty()) View.GONE else View.VISIBLE
        facts.set(f.parts, lead = f.lead)
        chips.set(emptyList(), genres = f.genres, language = f.language)
        story.text = f.plot
        val parts = split(f.people)
        people.forEachIndexed { i, v -> v.text = parts.getOrNull(i) ?: ""; v.visibility = if (i < parts.size && !shut) View.VISIBLE else View.GONE }
        story.visibility = if (f.plot.isEmpty()) View.GONE else View.VISIBLE
    }

    private var shut = false

    /**
     * A card in a list that opens with the remote: shut, it is the name, the facts and one line of story; open, the
     * size's own name, [storyLines] of story and the people
     */
    fun fold(open: Boolean, storyLines: Int = size.storyLines) {
        shut = !open
        name.textSize = if (open) size.nameSp else SHUT_NAME_SP
        story.textSize = if (open) size.storySp else SHUT_STORY_SP
        story.maxLines = if (open) storyLines else 1
        people.forEach { if (!open) it.visibility = View.GONE else if (it.text.isNotEmpty()) it.visibility = View.VISIBLE }
    }

    private companion object {
        const val SHUT_NAME_SP = 16f
        const val SHUT_STORY_SP = 12.5f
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
