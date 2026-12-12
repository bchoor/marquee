// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.icaruslab.marquee.marquee.Ui
import dev.icaruslab.marquee.marquee.dp
import dev.icaruslab.marquee.marquee.focusCard
import dev.icaruslab.marquee.marquee.label

/**
 * One line of a left-hand list (a show's seasons, Sports' leagues): the name, and its count as a right-aligned
 * [countChip] when there is one. The chosen line is Marquee orange, its chip filled; [chosen] repaints both.
 * The one template for these lists: every page that lists things down the left uses it.
 */
class ListLine(ctx: Context, text: String, chosen: Boolean, small: Boolean = false, count: Int? = null) : LinearLayout(ctx) {
    val words: TextView = ctx.label(text, if (small) 15f else 17f, Ui.TEXT, bold = !small)
    private val chip: TextView? = count?.let { ctx.countChip(it) }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        chip?.let { addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = ctx.dp(12) }) }
        isFocusable = true
        setPadding(ctx.dp(12), ctx.dp(if (small) 5 else 8), ctx.dp(12), ctx.dp(if (small) 5 else 8))
        focusCard(8, android.graphics.Color.TRANSPARENT, Ui.SURFACE_2)
        chosen(chosen)
    }

    /** Paints the line as the chosen one (orange name, filled chip) or not */
    fun chosen(on: Boolean) {
        isSelected = on
        words.setTextColor(if (on) Ui.ACCENT else Ui.TEXT)
        chip?.paintCount(on)
    }
}
