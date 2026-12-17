// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.widget.LinearLayout

/**
 * The left-hand anchors of a drawer: one [ListLine] per section (a season, a block of 100 episodes, a sport, a part
 * of the cast), each with its count. The remote on an anchor shows that section ([Anchor.focus]: a new section, or a
 * jump in one long list); OK goes into it ([Anchor.pick]). The page fills it; every drawer behaves the same.
 */
class Anchors(private val column: LinearLayout) {
    class Anchor(val label: String, val count: Int? = null, val small: Boolean = false, val focus: () -> Unit, val pick: () -> Unit)

    private val lines = ArrayList<ListLine>()
    var chosen = -1
        private set

    /** The anchors, with [chosen] lit; the remote stays on the chosen one if it was in the column */
    fun set(list: List<Anchor>, chosen: Int) {
        val had = column.hasFocus()
        column.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        lines.clear()
        this.chosen = chosen
        list.forEachIndexed { i, a ->
            val line = ListLine(column.context, a.label, i == chosen, a.small, a.count).apply {
                setOnClickListener { a.pick() }
                // the remote on an anchor shows its section (a press is not needed); posted, so a quick pass over it does nothing
                setOnFocusChangeListener { v, has -> if (has) v.post { if (v.hasFocus()) a.focus() } }
            }
            lines += line
            column.addView(line)
        }
        if (had) lines.getOrNull(chosen)?.requestFocus()
    }

    /** Lights anchor [i] (the list scrolled into its section) without moving the remote */
    fun choose(i: Int) {
        if (i == chosen) return
        chosen = i
        lines.forEachIndexed { j, l -> l.chosen(j == i) }
    }
}
