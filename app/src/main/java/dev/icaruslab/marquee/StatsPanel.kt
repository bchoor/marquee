package dev.icaruslab.marquee

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import dev.icaruslab.marquee.marquee.LogFile
import dev.icaruslab.marquee.marquee.Ui
import timber.log.Timber
import dev.icaruslab.marquee.marquee.round

/**
 * Stream stats, design A "Panel": a navy panel across the top of the picture with four columns
 * (Picture, Sound, Connection, This TV), each a headline, chips, real bars and a few plain rows.
 * Raw ids stay hidden until OK shows the details. The scrubber and buttons stay visible below it.
 */
class StatsPanel(private val ctx: Context, private val parent: FrameLayout) {
    data class Chip(val text: String, val color: Int, val solid: Boolean)
    /** Shares of the bar (0..1) with their colours, and an optional legend under it */
    data class Bar(val parts: List<Pair<Float, Int>>, val legend: List<Pair<String, Int>> = emptyList())
    data class Column(
        val label: String,
        val icon: Int,
        val headline: String,
        val headColor: Int = Ui.TEXT,
        val chips: List<Chip> = emptyList(),
        val bar: Bar? = null,
        val rows: List<Pair<String, String?>> = emptyList(),
        val raw: List<String> = emptyList(),
        /** A titled group of rows under the column's own rows */
        val section: Section? = null,
        /** A small bar chart under the rows (live: the last 30 s) */
        val chart: Chart? = null,
    )
    /**
     * One bar a second, and a dashed line at what the stream needs (both bits a second), with a caption that says so
     *
     */
    data class Chart(val values: List<Long>, val needs: Long?, val caption: List<String>)
    /** "── Thumbnail Scrubbing ──" and its rows */
    data class Section(val title: String, val rows: List<Pair<String, String?>>)

    private val wide = ctx.resources.configuration.screenWidthDp >= 720
    private val head: Typeface = ResourcesCompat.getFont(ctx, R.font.space_grotesk_bold) ?: Typeface.DEFAULT_BOLD
    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val line = 0x14FFFFFF
    // four equal columns; a value too long for its column wraps to a second line instead of being cut
    private val weights = listOf(1f, 1f, 1f, 1f)
    private val cells = mutableListOf<LinearLayout>()
    private val shown = mutableListOf<Column?>()
    /** The keys, drawn as small buttons: [OK] show details   [Back] close */
    private val hint = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    private val okWhat = TextView(ctx)
    var details = false
        private set

    val view = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = round(0xB30B1026.toInt(), 16, ctx, 1, line)  // 70% opaque, so the picture shows through
        setPadding(dp(8), dp(14), dp(8), dp(10))
        isFocusable = true
    }

    private val columns = LinearLayout(ctx).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
    /** Details: one row under all the columns, two columns wide, one line per item */
    private val detailsRow = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
    private var shownDetails: List<String>? = null

    init {
        view.addView(columns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(detailsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hint.setPadding(dp(16), dp(8), dp(16), 0)
        fun key(name: String) = TextView(ctx).apply {
            text = name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(Color.WHITE)
            typeface = medium
            background = round(Ui.BUTTON, 6, ctx)
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
        fun what(v: TextView, text: String) = v.apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Ui.MUTED)
            setPadding(dp(6), 0, dp(18), 0)
        }
        hint.addView(key("OK"))
        hint.addView(what(okWhat, ""))
        hint.addView(key("Back"))
        hint.addView(what(TextView(ctx), "close").apply { setPadding(dp(6), 0, 0, 0) })
        paintHint()
        view.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val inset = (ctx.resources.displayMetrics.widthPixels * 0.03f).toInt()
        parent.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            setMargins(inset, inset * 2 / 3, inset, 0)
        })
        view.requestFocus()
    }

    fun remove() = parent.removeView(view)

    fun toggleDetails() {
        details = !details
        shown.indices.forEach { shown[it] = null } // repaint everything
        shownDetails = null
        paintHint()
    }

    private fun paintHint() {
        okWhat.text = if (details) "hide details" else "show details"
    }

    fun show(cols: List<Column>) {
        while (cells.size < cols.size) {
            if (cells.isNotEmpty()) columns.addView(View(ctx).apply { setBackgroundColor(line) },
                if (wide) LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply { setMargins(0, dp(2), 0, dp(2)) }
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { setMargins(dp(16), dp(6), dp(16), dp(6)) })
            val cell = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
            columns.addView(cell,
                if (wide) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights.getOrElse(cells.size) { 1f })
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            cells += cell
            shown += null
        }
        cols.forEachIndexed { i, c -> if (shown[i] != c) { fill(cells[i], c); shown[i] = c } }
        val items = if (details) cols.flatMap { it.raw } else emptyList()
        if (items != shownDetails) { fillDetails(items); shownDetails = items }
    }

    private fun fillDetails(items: List<String>) {
        detailsRow.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        if (items.isEmpty()) return
        detailsRow.addView(View(ctx).apply {
            background = GradientDrawable().apply { setStroke(dp(1), 0x33FFFFFF, dp(4).toFloat(), dp(3).toFloat()) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { setMargins(0, dp(8), 0, dp(6)) })
        items.chunked(2).forEach { pair ->
            detailsRow.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                pair.forEach { addView(text(it, 10f, Ui.MUTED, Typeface.MONOSPACE), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
                if (pair.size == 1) addView(View(ctx), LinearLayout.LayoutParams(0, 0, 1f))
                setPadding(0, dp(1), 0, dp(1))
            })
        }
    }

    private fun fill(cell: LinearLayout, c: Column) {
        cell.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        // label: icon + caps
        cell.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(ctx).apply { setImageResource(c.icon); setColorFilter(Ui.PEACH) }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(6) })
            addView(text(c.label.uppercase(), 11f, Ui.PEACH, medium).apply { letterSpacing = 0.1f })
        })
        cell.addView(text(c.headline, 22f, c.headColor, head).apply { setPadding(0, dp(6), 0, dp(8)) })
        if (c.chips.isNotEmpty()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            c.chips.forEach { chip ->
                row.addView(text(chip.text, 12f, if (chip.solid) Ui.BG else chip.color, medium).apply {
                    background = round(if (chip.solid) chip.color else Color.TRANSPARENT, 6, ctx, if (chip.solid) 0 else 1, chip.color)
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
            }
            cell.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
        c.bar?.let { bar(cell, it) }
        rows(cell, c.rows)
        c.chart?.let { chart(cell, it) }
        c.section?.let { sec ->
            // the title, then a hairline to the column's edge
            cell.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(text(sec.title, 11f, Ui.MUTED, medium))
                addView(View(ctx).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(0, dp(1), 1f).apply { marginStart = dp(8) })
                setPadding(0, dp(8), 0, dp(2))
            })
            rows(cell, sec.rows)
        }
        // debug builds: every text the column now draws, in order (the emulator checks read this instead of a uiautomator
        // dump, which can't catch an idle moment while the panel redraws each half second)
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("stats drawn ${c.label}: " + texts(cell).joinToString(" | "))
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun rows(cell: LinearLayout, rows: List<Pair<String, String?>>) {
        rows.filter { !it.second.isNullOrEmpty() }.forEach { (k, v) ->
            cell.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(text(k, 13f, Ui.MUTED), LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(text(v!!, 13f, Ui.TEXT, lines = 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                setPadding(0, dp(2), 0, dp(2))
            })
        }
    }

    private fun chart(cell: LinearLayout, ch: Chart) {
        val barColor = Ui.TEXT and 0x00FFFFFF or (0xB3 shl 24)
        val bars = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = barColor }
        val dash = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Ui.PEACH; style = android.graphics.Paint.Style.STROKE; strokeWidth = dp(1).toFloat()
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(4).toFloat(), dp(3).toFloat()), 0f)
        }
        val n = 30
        cell.addView(object : View(ctx) {
            override fun onDraw(canvas: android.graphics.Canvas) {
                val top = maxOf(ch.values.maxOrNull() ?: 0L, ch.needs ?: 0L).takeIf { it > 0 } ?: return
                val h = height.toFloat(); val slot = width.toFloat() / n; val gap = slot * 0.25f
                // newest on the right; an empty second keeps its slot
                val start = n - ch.values.size
                ch.values.forEachIndexed { i, b ->
                    if (b <= 0) return@forEachIndexed
                    val x = (start + i) * slot
                    canvas.drawRect(x + gap / 2, h - h * b / top, x + slot - gap / 2, h, bars)
                }
                ch.needs?.takeIf { it > 0 }?.let { val y = (h - h * it / top).coerceIn(1f, h - 1f); canvas.drawLine(0f, y, width.toFloat(), y, dash) }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)).apply { topMargin = dp(6) })
        // the caption one short line each, so none is cut (the column is narrow)
        ch.caption.forEachIndexed { i, line ->
            val t = text(line, 11f, Ui.MUTED)
            cell.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(if (i == 0) 3 else 1); if (i == ch.caption.lastIndex) bottomMargin = dp(4) })
            // debug builds: whether the line fits as drawn (tools/screens/tests/live-link.sh L3)
            if (LogFile.debugLogging) t.post { Timber.tag("MarqueeLive").d("stats chart caption '$line' cut ${t.layout?.getEllipsisCount(0) ?: -1}") }
        }
    }

    private fun bar(cell: LinearLayout, b: Bar) {
        val track = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(0xFF1F2647.toInt(), 3, ctx)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        var used = 0f
        b.parts.forEach { (share, color) ->
            val s = share.coerceIn(0f, 1f - used)
            used += s
            if (s > 0f) track.addView(View(ctx).apply { setBackgroundColor(color) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, s))
        }
        if (used < 1f) track.addView(View(ctx), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - used))
        cell.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { bottomMargin = dp(if (b.legend.isEmpty()) 10 else 6) })
        if (b.legend.isNotEmpty()) {
            // one entry per line, so "Other apps 2,927 MB" is never cut
            val legend = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            b.legend.forEach { (name, color) ->
                legend.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(View(ctx).apply { background = round(color, 2, ctx) }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(5) })
                    addView(text(name, 11f, Ui.MUTED))
                    setPadding(0, dp(1), 0, dp(1))
                })
            }
            cell.addView(legend, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }
    }

    private fun text(s: String, sp: Float, color: Int, face: Typeface? = null, lines: Int = 1) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (face != null) typeface = face
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
}
