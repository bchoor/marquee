package dev.icaruslab.marquee.player

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The player's side menu, drawn in code: a title and a list of rows at the bottom right, over the video.
 * A menu can open another inside it ([push]); Back steps out one level at a time ([back]).
 */
class SidePanel(private val activity: Activity, host: FrameLayout, private val touched: () -> Unit) {
    /** What a row does once picked */
    enum class Then { CLOSE, STAY, MARK }

    private class Page(val title: String, val build: SidePanel.() -> Unit)

    private val pages = ArrayList<Page>()
    private val marks = ArrayList<TextView>()  // the rows of a one-of-many choice
    private var opener: View? = null
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private val heading = TextView(activity).apply {
        setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(12), dp(6), dp(12), dp(8))
    }
    private val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val view: LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = GradientDrawable().apply { setColor(0xF2141418.toInt()); cornerRadius = dp(14).toFloat(); setStroke(dp(1), 0x1FFFFFFF) }
        visibility = View.GONE
        addView(heading)
        addView(ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(list) })
    }

    init {
        host.addView(view, FrameLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply {
            marginEnd = dp(56); topMargin = dp(84); bottomMargin = dp(104)
        })
    }

    val isOpen get() = view.visibility == View.VISIBLE
    val title: String get() = pages.lastOrNull()?.title.orEmpty()
    /** The heading over the rows (subtitle timing writes its offset there) */
    fun heading(text: CharSequence) { heading.text = text }
    /** Every row's words, for the debug log */
    fun words() = (0 until list.childCount).joinToString("|") { (list.getChildAt(it) as? TextView)?.text ?: "" }

    /** Opens a fresh menu from [from] (focus goes back there when it closes) */
    fun open(from: View, title: String, build: SidePanel.() -> Unit) {
        opener = from
        pages.clear()
        push(title, build)
    }

    /** A menu inside the open one */
    fun push(title: String, build: SidePanel.() -> Unit) {
        pages.add(Page(title, build))
        draw()
    }

    /** Draws the current menu again (after its items changed) */
    fun redraw() {
        if (!isOpen) return
        // the remote stays on the row it was on (a pick that redraws must not move it to another choice)
        val at = focusable().indexOf(list.findFocus())
        draw(at)
    }

    private fun draw(keep: Int = -1) {
        val page = pages.lastOrNull() ?: return
        list.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        marks.clear()
        heading.text = page.title
        view.visibility = View.VISIBLE
        page.build(this)
        val rows = focusable()
        (rows.getOrNull(keep) ?: rows.firstOrNull { it.tag == ON } ?: rows.firstOrNull())?.requestFocus()
    }

    /** One level out; the last level closes the menu */
    fun back(): Boolean {
        if (!isOpen) return false
        if (pages.size > 1) { pages.removeAt(pages.size - 1); draw(); touched(); return true }
        return close()
    }

    fun close(): Boolean {
        if (!isOpen) return false
        view.visibility = View.GONE
        list.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        pages.clear()
        marks.clear()
        opener?.requestFocus()
        touched()
        return true
    }

    /** The remote inside the menu: Up and Down move, sideways does nothing. True when the key was used */
    fun key(code: Int): Boolean {
        if (!isOpen) return false
        val rows = focusable()
        val at = rows.indexOf(list.findFocus())
        val step = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> 0
            else -> return false
        }
        if (step != 0) rows.getOrNull(at + step)?.requestFocus()
        return true
    }

    private fun focusable() = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.isFocusable }

    /** A small grey line that starts a group of rows */
    fun section(text: String) {
        list.addView(TextView(activity).apply {
            this.text = text
            setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(12), dp(12), dp(12), dp(4))
        })
    }

    /**
     * A row. [on] puts a tick before it; with [Then.MARK] picking it moves the tick here and the menu stays,
     * to try the next. [value] shows on the right with an arrow: a row that opens a menu inside this one.
     */
    fun row(text: String, on: Boolean = false, then: Then = Then.CLOSE, value: String? = null, pick: () -> Unit): TextView {
        val row = Row(activity, value)
        fun paint(focused: Boolean) {
            val ticked = row.tag == ON
            row.setTextColor(if (focused) Color.BLACK else if (ticked) Color.WHITE else SOFT)
            row.text = if (ticked && value == null) "✓  $text" else text
            row.valueColor = if (focused) 0xFF5A5A5F.toInt() else DIM
        }
        row.apply {
            tag = if (on) ON else null
            contentDescription = text
            minHeight = dp(42)
            setPaddingRelative(dp(12), dp(6), dp(12), dp(6))
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textSize = 16f
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(8).toFloat() })
            }
            isFocusable = true
            setOnFocusChangeListener { v, has ->
                paint(has)
                if (has) dev.icaruslab.marquee.marquee.paneSeen("player", v, list.indexOfChild(v), list.childCount)
            }
            setOnClickListener {
                pick()
                when (then) {
                    Then.CLOSE -> if (value == null) close()
                    Then.STAY -> Unit
                    Then.MARK -> {
                        for (m in marks) {
                            m.tag = if (m === row) ON else null
                            m.text = if (m === row) "✓  ${m.contentDescription}" else m.contentDescription
                            m.setTextColor(if (m.hasFocus()) Color.BLACK else if (m === row) Color.WHITE else SOFT)
                        }
                    }
                }
                touched()
            }
        }
        if (then == Then.MARK) marks.add(row)
        paint(false)
        list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }

    /** A row that also shows a value at its right end, with an arrow: what the menu inside it is set to now */
    private class Row(context: android.content.Context, private val value: String?) : androidx.appcompat.widget.AppCompatTextView(context) {
        var valueColor = DIM
            set(c) { field = c; invalidate() }
        private val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val shown = value?.let { "$it  ›" } ?: return
            ink.textSize = textSize * 0.88f
            ink.color = valueColor
            ink.typeface = typeface
            canvas.drawText(shown, width - paddingRight - ink.measureText(shown), baseline.toFloat(), ink)
        }
    }

    private companion object {
        const val ON = "on"
        val DIM = Color.argb(153, 255, 255, 255)
        val SOFT = Color.argb(204, 255, 255, 255)
    }
}
