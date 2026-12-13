// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.modern

import android.content.Context
import android.widget.TextView
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import dev.icaruslab.marquee.marquee.Ui
import dev.icaruslab.marquee.marquee.dp
import dev.icaruslab.marquee.marquee.label
import dev.icaruslab.marquee.marquee.pill
import dev.icaruslab.marquee.marquee.round

/**
 * Modern's Discover: the filters are removable tokens under the page line and "+ Add filter" opens the panel of
 * groups (Type, Industry, Genre, Studio, Years, Rating). The data and the TMDB asks are Discover's own; this file
 * holds what only this look has: the Industry choices and the token.
 */
object ModernDiscover {
    /**
     * Industry = a group of original languages on TMDB (name to ISO 639-1 codes joined with "|", any of them):
     * a film is of an industry by the language it was made in, wherever it was shot
     */
    val INDUSTRIES = listOf(
        "Hollywood" to "en",
        "Indian" to "hi|ta|te|ml|kn|bn|mr|pa",
        "Korean" to "ko",
        "Japanese" to "ja",
        "Chinese" to "zh|cn",
        "European" to "fr|de|it|nl|sv|da|no|fi|pl|ru",
        "Latin" to "es|pt",
    )

    /** One filter set: its name and a ✕; OK removes it */
    fun token(ctx: Context, name: String, remove: () -> Unit): TextView = ctx.pill(listOf("$name  ✕"), on = true).apply {
        contentDescription = "Remove $name"
        setOnClickListener { remove() }
    }

    /** A line's text on a dark round chip, so it reads over the page's art; an empty text hides the chip */
    fun chipLook(tv: TextView) = tv.apply {
        gravity = Gravity.CENTER
        setTextColor(Ui.TEXT)
        setPadding(context.dp(10), context.dp(3), context.dp(10), context.dp(3))
        background = round(Ui.PANEL, Ui.PILL_R, context)
        visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE }
        })
    }

    /** The line's text when no filter is set */
    fun noFilters(ctx: Context): TextView = chipLook(ctx.label("No filters: everything", 12f))
}
