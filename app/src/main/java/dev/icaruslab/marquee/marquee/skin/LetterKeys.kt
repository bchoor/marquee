// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.icaruslab.marquee.R
import dev.icaruslab.marquee.marquee.Ui
import dev.icaruslab.marquee.marquee.dp
import dev.icaruslab.marquee.marquee.label
import dev.icaruslab.marquee.marquee.round

/**
 * The app's own letter keyboard for the remote: a to z and 0 to 9 in rows of six, then space, delete and clear.
 * The arrows move over the keys; OK types. [type] gets a letter or digit, " " for space, [DELETE] or [CLEAR].
 * It types into nothing itself: the page owns the words.
 */
class LetterKeys(ctx: Context, private val type: (String) -> Unit) {
    val view: LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    /** The first key (a): where the remote lands */
    lateinit var first: View
        private set

    init {
        val chars = ('a'..'z').map { it.toString() } + (1..9).map { it.toString() } + "0"
        chars.chunked(COLS).forEach { line -> row(ctx, line.map { c -> key(ctx, c, c, 1) }) }
        row(ctx, listOf(key(ctx, "space", " ", 2), key(ctx, "", DELETE, 2, R.drawable.ic_mq_back), key(ctx, "clear", CLEAR, 2)))
    }

    private fun row(ctx: Context, keys: List<Pair<TextView, Int>>) {
        val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        keys.forEachIndexed { i, (k, span) ->
            r.addView(k, LinearLayout.LayoutParams(ctx.dp(KEY_W * span + GAP * (span - 1)), ctx.dp(KEY_H)).apply { if (i > 0) marginStart = ctx.dp(GAP) })
        }
        view.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            if (view.childCount > 0) topMargin = ctx.dp(GAP)
        })
    }

    private fun key(ctx: Context, name: String, sends: String, span: Int, icon: Int? = null): Pair<TextView, Int> {
        val k = ctx.label(name, if (name.length > 1) 12f else 15f, Ui.TEXT).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            contentDescription = if (sends == DELETE) "delete" else name
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, 8, ctx))
                addState(intArrayOf(), round(Ui.SURFACE_2, 8, ctx))
            }
            val fg = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, Ui.TEXT))
            setTextColor(fg)
            if (icon != null) {
                val d = androidx.core.content.ContextCompat.getDrawable(ctx, icon)!!.mutate()
                d.setTintList(fg)
                val s = ctx.dp(16)
                d.setBounds(0, 0, s, s)
                setCompoundDrawablesRelative(d, null, null, null)
                // the icon alone, in the middle of the key
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(ctx.dp((KEY_W * span + GAP * (span - 1) - 16) / 2), 0, 0, 0)
            }
            setOnClickListener { type(sends) }
        }
        if (!::first.isInitialized) first = k
        return k to span
    }

    companion object {
        const val DELETE = "\b"
        const val CLEAR = "\u0018"
        private const val COLS = 6
        /** A key, in dp: six across fill the keyboard's [WIDTH] */
        private const val KEY_W = 38
        private const val KEY_H = 30
        private const val GAP = 5
        const val WIDTH = KEY_W * COLS + GAP * (COLS - 1)
    }
}
