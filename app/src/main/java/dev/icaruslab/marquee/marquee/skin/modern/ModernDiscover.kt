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
    /** Industry = the title's original language on TMDB (name to ISO 639-1 code) */
    val INDUSTRIES = listOf("Hollywood" to "en", "Bollywood" to "hi", "Korean" to "ko", "Japanese" to "ja",
        "French" to "fr", "Spanish" to "es", "German" to "de", "Italian" to "it", "Tamil" to "ta", "Telugu" to "te")

    fun industryName(code: String) = INDUSTRIES.firstOrNull { it.second == code }?.first ?: code

    /** One filter set: its name and a ✕; OK removes it */
    fun token(ctx: Context, name: String, remove: () -> Unit): TextView = ctx.pill(listOf("$name  ✕"), on = true).apply {
        contentDescription = "Remove $name"
        setOnClickListener { remove() }
    }
}
