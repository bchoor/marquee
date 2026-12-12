// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.content.Context
import android.view.Gravity
import android.widget.TextView
import dev.icaruslab.marquee.marquee.Ui
import dev.icaruslab.marquee.marquee.dp
import dev.icaruslab.marquee.marquee.label
import dev.icaruslab.marquee.marquee.round

/**
 * A count at the end of a line (a season's episodes): a round pill with a thin neutral outline and muted figures;
 * [on] (the chosen line) fills it Marquee orange with navy figures.
 */
fun Context.countChip(n: Int, on: Boolean = false): TextView = label(n.toString(), 12f, bold = true).apply {
    gravity = Gravity.CENTER
    minWidth = dp(30)
    setPadding(dp(9), dp(2), dp(9), dp(2))
    paintCount(on)
}

/** The chip as [on] or at rest */
fun TextView.paintCount(on: Boolean) {
    setTextColor(if (on) Ui.BG else Ui.MUTED)
    background = if (on) round(Ui.ACCENT, Ui.PILL_R, context) else round(Ui.CLEAR, Ui.PILL_R, context, 1, Ui.CHIP_EDGE)
}
