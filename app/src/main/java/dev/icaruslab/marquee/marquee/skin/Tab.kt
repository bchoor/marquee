// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.widget.TextView
import dev.icaruslab.marquee.marquee.Ui
import dev.icaruslab.marquee.marquee.dp
import dev.icaruslab.marquee.marquee.label
import dev.icaruslab.marquee.marquee.round

/**
 * One tab of the Modern tab bar (a title page's Episodes · Similar titles · Cast, Search's All · Movies · Shows):
 * muted words at rest, a soft pill when chosen ([TextView.isSelected]), white with navy words under the remote.
 */
fun Context.skinTab(text: CharSequence, sizeSp: Float = 18f): TextView = label(text, sizeSp, Ui.MUTED, bold = true).apply {
    isFocusable = true
    isClickable = true
    setPadding(dp(18), dp(8), dp(18), dp(8))
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, Ui.PILL_R, context))
        addState(intArrayOf(android.R.attr.state_selected), round(Ui.BUTTON, Ui.PILL_R, context))
        addState(intArrayOf(), round(Color.TRANSPARENT, Ui.PILL_R, context))
    }
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()),
        intArrayOf(Ui.BG, Ui.TEXT, Ui.MUTED)))
}
