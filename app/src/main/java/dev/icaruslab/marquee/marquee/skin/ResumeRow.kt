// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.icaruslab.marquee.marquee.*

/**
 * The Resume row, one template wherever a title can be played from (a title page's hero, a film card):
 *   [▶ Resume · S1 E2]   ▬▬▬▬▬───  40 min left
 *                        4K DV Atmos  ·  27.1 GB  ·  Add-on A
 * [follow] true: the button lights with its parent (a focusable card) instead of taking the remote itself.
 */
class ResumeRow(ctx: Context, follow: Boolean = false) {
    val view = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
    val button: LinearLayout = ctx.pillButton(Icons.PLAY, "Play", primary = true)
    private val words: TextView = firstText(button)!!
    private val progress = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
    private val bar = View(ctx).apply { background = round(Ui.ACCENT, 2, ctx) }
    private val left = ctx.label("", 13f, Ui.TEXT, bold = true, lines = 1)
    private val source = ctx.label("", 12f, Ui.MUTED, lines = 1)
    private val barW = ctx.dp(W)

    init {
        if (follow) { button.isFocusable = false; dupState(button) } else button.isFocusable = true
        view.addView(button)
        val info = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val track = FrameLayout(ctx).apply { background = round(Ui.TRACK, 2, ctx) }
        track.addView(bar, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))
        progress.addView(track, LinearLayout.LayoutParams(barW, ctx.dp(4)))
        progress.addView(left, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = ctx.dp(10) })
        info.addView(progress)
        info.addView(source, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = ctx.dp(4) })
        view.addView(info, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = ctx.dp(18) })
    }

    /** [text] the button's words; [pct] how far in (0 hides the bar); [leftText] "40 min left"; [src] the source it plays */
    fun set(text: String, pct: Float, leftText: String, src: String) {
        if (words.text.toString() != text) words.text = text
        progress.visibility = if (pct > 0f) View.VISIBLE else View.GONE
        bar.layoutParams = bar.layoutParams.apply { width = (barW * pct.coerceIn(0f, 1f)).toInt() }
        if (left.text.toString() != leftText) left.text = leftText
        if (source.text.toString() != src) source.text = src
        source.visibility = if (src.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun firstText(v: View): TextView? = when (v) {
        is TextView -> v
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { firstText(v.getChildAt(it)) }
        else -> null
    }

    private fun dupState(v: View) {
        v.isDuplicateParentStateEnabled = true
    }

    companion object {
        /** The progress bar's length */
        const val W = 120
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
