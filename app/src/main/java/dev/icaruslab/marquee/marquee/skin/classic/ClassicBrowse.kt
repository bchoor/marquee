// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.classic

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.icaruslab.marquee.marquee.*
import dev.icaruslab.marquee.marquee.skin.HeroPart

/**
 * A browse page's layout: the hero's art top right, then down the left from the content edge (92 dp):
 * the page line (if any), the hero, and 12 dp under it the page's rows or grid, to the bottom.
 */
internal fun PageActivity.classicBrowse(line: PageLine?, hero: HeroPart, body: View, second: View?): FrameLayout = FrameLayout(this).apply {
    val artH = dp(if (line == null) Ui.ART_H else Ui.ART_H_LINE)
    addView(hero.art, FrameLayout.LayoutParams(dp(Ui.ART_W), artH, Gravity.TOP or Gravity.END))
    val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    if (line != null) column.addView(line.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(Ui.LINE_H)).apply {
        topMargin = dp(Ui.LINE_TOP); marginStart = dp(Ui.EDGE); marginEnd = dp(Ui.LINE_END)
    })
    // a second line under the page line (Like these: the titles picked), the hero lower by as much
    if (second != null) column.addView(second, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(Ui.SECOND_H)).apply {
        topMargin = dp(Ui.SECOND_TOP - Ui.LINE_TOP - Ui.LINE_H); marginStart = dp(Ui.EDGE); marginEnd = dp(Ui.LINE_END)
    })
    val heroTop = when {
        line == null -> Ui.HERO_TOP
        second == null -> Ui.HERO_TOP_LINE - Ui.LINE_TOP - Ui.LINE_H
        else -> Ui.HERO_TOP_SECOND - Ui.SECOND_TOP - Ui.SECOND_H
    }
    column.addView(hero.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(heroTop); marginStart = dp(Ui.EDGE)
    })
    // rows and grids lay out their own first item at the content edge (they scroll under the menu's icons)
    column.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(Ui.ROWS_GAP); marginStart = dp(Ui.RAIL) })
    addView(column, match())
}

