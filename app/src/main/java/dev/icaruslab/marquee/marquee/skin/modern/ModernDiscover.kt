// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.modern

import android.content.Context
import android.widget.TextView
import dev.icaruslab.marquee.marquee.pill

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

    fun industryName(code: String) = INDUSTRIES.firstOrNull { it.second == code }?.first ?: code

    /** One filter set: its name and a ✕; OK removes it */
    fun token(ctx: Context, name: String, remove: () -> Unit): TextView = ctx.pill(listOf("$name  ✕"), on = true).apply {
        contentDescription = "Remove $name"
        setOnClickListener { remove() }
    }
}
