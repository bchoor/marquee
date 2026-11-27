package com.notdxbi.dxbi.tv.marquee

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil3.load
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * The frame every screen sits in, as approved in the UI system (Bikram, 2026-11-27):
 *
 *   ┌──────┬────────────────────────────────────────────────┬─────────┐
 *   │ side │ page line (browse pages with controls)         │ filter  │
 *   │ menu │ hero, then rows or a grid   (browse pages)     │ sheet   │
 *   │ 76dp │ header + list | sources     (title pages)      │ 330 dp  │
 *   └──────┴────────────────────────────────────────────────┴─────────┘
 *
 * Screens never build their own menu, sheet, page line, hero or keys: they give the frame their
 * content and answer two questions (what the menu marks as "here", and which sheet ▶ opens at the
 * right edge of a list). The keys are the same on every screen, handled here:
 *   ◀ where nothing is to the left  -> the side menu
 *   ▶ where nothing is to the right -> that list's filter sheet, if it has one
 *   Back -> closes the sheet or menu; leaves a title page; on a browse page opens the menu,
 *           and from the menu asks "Press Back again to exit"
 */

/** Every screen: the side menu, the sheet, the keys and Back */
abstract class PageActivity : AppCompatActivity() {
    /** The menu item drawn in gold */
    protected abstract val area: String
    /** A browse page (Back goes to the menu) or a title page (Back leaves it) */
    protected open val topLevel: Boolean = true

    lateinit var menu: SideMenu
        private set
    private lateinit var root: FrameLayout
    private lateinit var shade: View
    private lateinit var exitNote: TextView
    private var sheet: Sheet? = null
    private var lastContent: View? = null
    /** When the remote last moved: the menu opens on a fresh ◀ only, never while racing along a row */
    private var movedAt = 0L

    /** The screen's content goes in the frame, under the menu and the sheets */
    /** The page's ground: navy, or see-through over a playing Live TV channel */
    protected open val pageBackground: Int get() = Ui.BG

    protected fun setFrame(content: View) {
        root = FrameLayout(this).apply { setBackgroundColor(pageBackground) }
        root.addView(content, match())
        shade = View(this).apply { setBackgroundColor(Ui.SCRIM); visibility = View.GONE }
        root.addView(shade, match())
        menu = SideMenu(this, area) { go(it) }
        root.addView(menu.view, FrameLayout.LayoutParams(dp(Ui.RAIL), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        exitNote = label("Press Back again to exit Marquee", 16f, Ui.TEXT, bold = true).apply {
            background = round(Ui.SURFACE, 24, this@PageActivity, 1, Ui.ACCENT)
            setPadding(dp(26), dp(14), dp(26), dp(14))
            visibility = View.GONE
            elevation = dp(12).toFloat()
        }
        root.addView(exitNote, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(56) })
        setContentView(root)
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            movedAt = android.os.SystemClock.uptimeMillis()
            val inMenu = now != null && menu.contains(now)
            if (now != null && !inMenu && sheet?.contains(now) != true) lastContent = now
            menu.open(inMenu)
            paintShade()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
    }

    /** Something over the whole frame (Home's splash) */
    protected fun overlay(v: View) = root.addView(v, match())

    /** Adds a sheet (filters) to the frame; it shows when ▶ reaches a list's right edge */
    protected fun addSheet(s: Sheet) {
        root.addView(s.view, FrameLayout.LayoutParams(dp(Ui.SHEET_W), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
    }

    /** The sheet ▶ opens from [focused], at the right edge of its list; null: nothing to filter */
    protected open fun sheetFor(focused: View): Sheet? = null

    /** A sheet opened or closed: a panel beside it may change its surface */
    protected open fun onSheet(open: Boolean) {}

    fun openSheet(s: Sheet) {
        sheet = s
        s.show(true)
        paintShade()
        onSheet(true)
        s.focusFirst()
    }

    fun closeSheet() {
        val s = sheet ?: return
        sheet = null
        s.show(false)
        paintShade()
        onSheet(false)
        backToContent()
    }

    val sheetOpen get() = sheet != null

    fun openMenu() = menu.focus()

    /** Where the remote was before the menu or a sheet took it */
    protected fun backToContent() {
        val v = lastContent
        if (v != null && v.isAttachedToWindow && v.isShown && v.requestFocus()) return
        firstFocus()?.requestFocus()
    }

    /** Where the remote lands when the page has nothing to go back to */
    protected open fun firstFocus(): View? = null

    /** Whether an open sheet darkens the page (Discover); a title page moves its panel beside the sheet instead */
    protected open val sheetShade = true

    private fun paintShade() {
        shade.visibility = if (menu.isOpen || (sheet != null && sheetShade)) View.VISIBLE else View.GONE
    }

    /** A menu item: the Home pages switch in place on Home, the rest open their screen */
    protected open fun showArea(key: String): Boolean = false

    protected fun go(key: String) {
        if (showArea(key)) return
        when (key) {
            "search" -> startActivity(Intent(this, SearchActivity::class.java))
            "discover" -> startActivity(Intent(this, DiscoverActivity::class.java))
            "live" -> { Live.open(this); return }
            "settings" -> startActivity(Intent(this, SettingsActivity::class.java))
            else -> startActivity(Intent(this, HomeActivity::class.java).putExtra("page", key).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        // one browse page replaces another; Home stays underneath them all
        if (topLevel && this !is HomeActivity) finish()
    }

    open fun back() {
        when {
            sheet != null -> closeSheet()
            menu.isOpen && !topLevel -> backToContent()
            menu.isOpen -> askExit()
            topLevel -> openMenu()
            else -> finish()
        }
    }

    private val hideExit = Runnable { exitNote.animate().alpha(0f).setDuration(200).withEndAction { exitNote.visibility = View.GONE }.start() }

    private fun askExit() {
        if (exitNote.visibility == View.VISIBLE) {
            // a clean close: the next launch starts fresh
            finishAffinity()
            exitNote.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 300)
            return
        }
        exitNote.alpha = 0f
        exitNote.visibility = View.VISIBLE
        exitNote.animate().alpha(1f).setDuration(150).start()
        exitNote.removeCallbacks(hideExit)
        exitNote.postDelayed(hideExit, 3_000)
    }

    /** The edges, the same on every screen; a screen with its own moves calls [edge] when it runs out of room */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || !::menu.isInitialized) return super.dispatchKeyEvent(event)
        val f = currentFocus ?: return super.dispatchKeyEvent(event)
        val code = event.keyCode
        if (menu.contains(f)) return menu.key(code) { backToContent() } || super.dispatchKeyEvent(event)
        val s = sheet
        if (s != null && s.contains(f)) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && f.focusSearch(View.FOCUS_LEFT).let { it == null || !s.contains(it) }) { closeSheet(); return true }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && f.focusSearch(View.FOCUS_RIGHT).let { it == null || !s.contains(it) }) return true
            return super.dispatchKeyEvent(event)
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            val dir = if (code == KeyEvent.KEYCODE_DPAD_LEFT) View.FOCUS_LEFT else View.FOCUS_RIGHT
            val next = f.focusSearch(dir)
            if (next == null || menu.contains(next) || (sheet == null && Sheet.isSheet(next))) { edge(dir, f, event); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    /** The remote ran out of room going [dir] from [f]: ◀ opens the menu, ▶ the list's filter sheet */
    fun edge(dir: Int, f: View, event: KeyEvent) {
        if (dir == View.FOCUS_LEFT) {
            if (event.repeatCount == 0 && event.eventTime - movedAt > 250) openMenu()
        } else if (event.repeatCount == 0) sheetFor(f)?.let { openSheet(it) }
    }
}

/**
 * The side menu: icons on every page; ◀ at the left edge opens it with names. The current area is gold.
 * Search, Discover, Home, Live TV, Shows, Movies, Collections, My List, Settings.
 */
class SideMenu(private val act: PageActivity, private var here: String, private val pick: (String) -> Unit) {
    class Entry(val key: String, val icon: Int, val name: String)

    private val entries = listOf(
        Entry("search", R.drawable.ic_mq_search, "Search"),
        Entry("discover", R.drawable.ic_mq_discover, "Discover"),
        Entry(HomeActivity.HOME, R.drawable.ic_mq_home, "Home"),
        Entry("live", R.drawable.ic_mq_live, "Live TV"),
        Entry(HomeActivity.SHOWS, R.drawable.ic_mq_tv, "Shows"),
        Entry(HomeActivity.MOVIES, R.drawable.ic_mq_movie, "Movies"),
        Entry(HomeActivity.COLLECTIONS, R.drawable.ic_mq_collections, "Collections"),
        Entry(HomeActivity.ANIME, R.drawable.ic_mq_anime, "Anime"),
        Entry(HomeActivity.MY_LIST, R.drawable.ic_mq_add, "My List"),
        Entry("settings", R.drawable.ic_mq_settings, "Settings"),
    )
    private val items = LinkedHashMap<String, LinearLayout>()
    var isOpen = false
        private set

    val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        // the icons sit centred in the 76 dp rail: 16 + 10 + 24 + 10 + 16
        setPadding(act.dp(16), 0, act.dp(16), 0)
        background = shutBackground()
        clipChildren = false
    }

    init {
        for (e in entries) {
            val item = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(act.dp(10), act.dp(7), act.dp(10), act.dp(7))
                isFocusable = true
                isClickable = true
                contentDescription = e.name
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), round(Ui.MENU_FOCUS, 6, act))
                    addState(intArrayOf(), round(Color.TRANSPARENT, 6, act))
                }
                addView(ImageView(act).apply { setImageResource(e.icon) }, LinearLayout.LayoutParams(act.dp(24), act.dp(24)))
                addView(act.label(e.name, 17f, bold = true).apply { visibility = View.GONE; isDuplicateParentStateEnabled = true },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = act.dp(12) })
                setOnClickListener { pick(e.key) }
            }
            items[e.key] = item
            view.addView(item, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        shown()
        paint()
    }

    private fun shutBackground() = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.MENU_SHUT, Color.TRANSPARENT))
    private fun openBackground() = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.MENU_OPEN, Ui.MENU_OPEN_MID, Color.TRANSPARENT))

    /** The menu's pages, as chosen in Settings (Shows, Movies, Collections, Anime, My List) */
    fun shown() {
        val prefs = act.getSharedPreferences("marquee", android.content.Context.MODE_PRIVATE)
        for ((key, on) in listOf(HomeActivity.MOVIES to Prefs.showMovies, HomeActivity.COLLECTIONS to Prefs.showMovies, HomeActivity.SHOWS to Prefs.showShows,
            HomeActivity.ANIME to prefs.getBoolean("anime", false), HomeActivity.MY_LIST to Prefs.showLibrary))
            items[key]?.visibility = if (on) View.VISIBLE else View.GONE
    }

    fun mark(key: String) { here = key; paint() }

    /** Whether a page is in the menu (Settings can hide Shows, Movies, My List…) */
    fun visible(key: String) = items[key]?.visibility == View.VISIBLE

    /** Here is gold; the rest white, names grey until the remote is on them */
    private fun paint() {
        for ((key, item) in items) {
            val gold = key == here
            (item.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (gold) Ui.WARN else Color.WHITE)
            (item.getChildAt(1) as TextView).setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(Color.WHITE, if (gold) Ui.WARN else Ui.MUTED)))
        }
    }

    fun contains(v: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === view) return true; p = p.parent as? View }
        return false
    }

    fun open(on: Boolean) {
        if (on == isOpen) return
        isOpen = on
        view.layoutParams = view.layoutParams.apply { width = act.dp(if (on) Ui.RAIL_OPEN else Ui.RAIL) }
        view.background = if (on) openBackground() else shutBackground()
        for (item in items.values) item.getChildAt(1).visibility = if (on) View.VISIBLE else View.GONE
    }

    /** The remote goes to the item for this page */
    fun focus() { (items[here]?.takeIf { it.visibility == View.VISIBLE } ?: items.values.first { it.visibility == View.VISIBLE }).requestFocus() }

    /** ▲ ▼ move through the items, ▶ goes back to the page */
    fun key(code: Int, close: () -> Unit): Boolean {
        val list = items.values.filter { it.visibility == View.VISIBLE }
        val i = list.indexOfFirst { it.isFocused }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> if (i > 0) list[i - 1].requestFocus()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (i in 0 until list.size - 1) list[i + 1].requestFocus()
            KeyEvent.KEYCODE_DPAD_RIGHT -> close()
            KeyEvent.KEYCODE_DPAD_LEFT -> {}
            else -> return false
        }
        return true
    }
}

/**
 * The page line, at the top of a browse page that has controls (Search, Discover): every part on one
 * centre line, 11 dp apart, starting at the content edge. A part given [push] goes to the right end.
 */
class PageLine(private val ctx: android.content.Context) {
    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    fun add(v: View, push: Boolean = false, width: Int = ViewGroup.LayoutParams.WRAP_CONTENT): PageLine {
        if (push) view.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        view.addView(v, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (view.childCount > 0 && !push) marginStart = ctx.dp(11)
        })
        return this
    }
}

/** The page's name on the page line (Discover) */
fun android.content.Context.pageTitle(text: String) = label(text, 20f, bold = true)

/**
 * Tabs: one rounded track, the chosen tab peach (Discover: Browse · Like these).
 * [pick] gets the tab's index on OK.
 */
class Tabs(ctx: android.content.Context, names: List<String>, chosen: Int, private val pick: (Int) -> Unit) {
    private val tabs = mutableListOf<TextView>()
    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = round(Ui.FILL, 19, ctx)
        setPadding(ctx.dp(2), ctx.dp(2), ctx.dp(2), ctx.dp(2))
        clipChildren = false
        clipToPadding = false
    }

    init {
        names.forEachIndexed { i, n ->
            val t = ctx.label(n, 12f, bold = true).apply {
                setPadding(ctx.dp(10), ctx.dp(3), ctx.dp(10), ctx.dp(3))
                background = ringed(Color.TRANSPARENT, Ui.PEACH, 19, ctx)
                setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(Ui.BG, Ui.MUTED)))
                setOnClickListener { choose(i); pick(i) }
                focusGrow(Ui.PILL_GROW)
            }
            tabs += t
            view.addView(t)
        }
        choose(chosen)
    }

    fun choose(i: Int) { tabs.forEachIndexed { j, t -> t.isSelected = j == i } }
    fun focus() { tabs.firstOrNull { it.isSelected }?.requestFocus() }
}

/**
 * A pill on a line: Discover's filter summary ("Movies · Sci-Fi · 2010s ▶"), the sources' filter
 * ("All · Any quality ▶"), a recent search. Parts are joined by muted dots; [arrow] adds the ▶ that
 * says it opens a sheet. [on] paints it peach (a filter is set).
 */
fun android.content.Context.pill(parts: List<String>, arrow: Boolean = false, sizeSp: Float = 12f, on: Boolean = false, icon: Int? = null, quiet: Boolean = false): TextView =
    label("", sizeSp, bold = true).apply {
        // the room around the words grows with them: 12 sp -> 10 / 4 dp, 10 sp -> 9 / 3 dp
        val h = kotlin.math.round(sizeSp * 0.85f).toInt()
        val v = kotlin.math.round(sizeSp / 3f).toInt()
        setPadding(dp(h), dp(v), dp(h), dp(v))
        // quiet: muted words at rest (the sources' filter summary), the text colour once a filter is on
        if (quiet) tag = QUIET
        isFocusable = true
        isClickable = true
        if (icon != null) {
            val d = androidx.core.content.ContextCompat.getDrawable(context, icon)!!.mutate()
            val size = (sizeSp * resources.displayMetrics.scaledDensity).toInt()
            d.setBounds(0, 0, size, size)
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = dp(7)
        }
        setPillText(parts, arrow, on)
        focusGrow(Ui.PILL_GROW)
    }

private const val QUIET = "marquee-quiet-pill"

fun TextView.setPillText(parts: List<String>, arrow: Boolean = false, on: Boolean = false) {
    val fg = if (on) Ui.BG else if (tag == QUIET) Ui.MUTED else Ui.TEXT
    val soft = if (on) Ui.BG else Ui.MUTED
    val s = SpannableStringBuilder()
    parts.filter { it.isNotEmpty() }.forEachIndexed { i, p ->
        if (i > 0) { val a = s.length; s.append("  ·  "); s.setSpan(ForegroundColorSpan(soft), a, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        s.append(p)
    }
    if (arrow) { val a = s.length; s.append("  ▶"); s.setSpan(ForegroundColorSpan(if (on) Ui.BG else Ui.PEACH), a, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    text = s
    setTextColor(fg)
    compoundDrawablesRelative[0]?.setTint(if (on) Ui.BG else Ui.MUTED)
    background = ringed(if (on) Ui.PEACH else Ui.FILL, if (on) Ui.PEACH else Ui.FILL, 19, context)
}

/** A chip in a sheet or a pill row: [on] is the chosen one (peach). Focused: the white ring. */
fun android.content.Context.chipOf(text: String, sizeSp: Float = 13f): TextView = label(text, sizeSp, bold = true).apply {
    setPadding(dp(11), dp(5), dp(11), dp(5))
    background = ringed(Ui.CHIP, Ui.PEACH, 19, this@chipOf)
    setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(Ui.BG, Ui.TEXT)))
    focusGrow(Ui.PILL_GROW)
}

/** A background that is [rest] (or [chosen] when selected) with the 2 dp white focus ring when the remote is on it */
fun ringed(rest: Int, chosen: Int, radiusDp: Int, ctx: android.content.Context) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_selected), round(chosen, radiusDp, ctx, 2, Color.WHITE))
    addState(intArrayOf(android.R.attr.state_focused), round(Ui.FILL_FOCUSED, radiusDp, ctx, 2, Color.WHITE))
    addState(intArrayOf(android.R.attr.state_selected), round(chosen, radiusDp, ctx))
    addState(intArrayOf(), round(rest, radiusDp, ctx))
}

/** Lays its children out in lines that wrap, like words (a sheet's chips) */
class Flow(ctx: android.content.Context, private val gapDp: Int = 5) : ViewGroup(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val max = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val gap = dp(gapDp)
        var x = 0; var y = 0; var line = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            measureChild(c, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), heightMeasureSpec)
            if (x > 0 && x + c.measuredWidth > max) { x = 0; y += line + gap; line = 0 }
            x += c.measuredWidth + gap
            line = maxOf(line, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + line + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val max = r - l - paddingLeft - paddingRight
        val gap = dp(gapDp)
        var x = 0; var y = 0; var line = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > max) { x = 0; y += line + gap; line = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gap
            line = maxOf(line, c.measuredHeight)
        }
    }
}

/**
 * The filter sheet: 330 dp from the right, the page darkened and showing through. A title, groups of
 * chips (each group's label in small capitals), and "Back close" at the foot. The list behind updates
 * as chips are picked. The same sheet for sources and for Discover.
 */
class Sheet(private val ctx: android.content.Context, title: String) {
    private val heading = ctx.label(title, 18f, bold = true)
    private val note = ctx.label("", 11f, Ui.MUTED)
    private val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
    }
    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setBackgroundColor(Ui.SHEET)
        elevation = ctx.dp(16).toFloat()
        setPadding(ctx.dp(18), ctx.dp(22), ctx.dp(18), ctx.dp(22))
        tag = TAG
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(heading)
        head.addView(note, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ctx.dp(10) })
        addView(head)
        addView(vScroll(ctx, body), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = ctx.dp(9) })
        addView(ctx.keyHint("BACK", "close"), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(12) })
    }

    /** "3 of 9": what the picks leave */
    fun note(text: String) { note.text = text }

    fun clear() = body.removeAllViews()

    /**
     * One group: its label, then its chips. [isOn] says which are chosen; [pick] runs on OK and the
     * group is repainted (single choice or switches, as the screen decides in [pick]).
     */
    fun group(name: String, options: List<String>, isOn: (Int) -> Boolean, pick: (Int) -> Unit) {
        body.addView(ctx.label(name.uppercase(), 10f, Ui.MUTED, bold = true).apply { letterSpacing = 0.1f },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = if (body.childCount == 0) 0 else ctx.dp(12) })
        val flow = Flow(ctx).apply { clipChildren = false; clipToPadding = false }
        val chips = options.mapIndexed { i, o -> ctx.chipOf(o).apply { isSelected = isOn(i) } }
        chips.forEachIndexed { i, c ->
            c.setOnClickListener { pick(i); chips.forEachIndexed { j, other -> other.isSelected = isOn(j) } }
            flow.addView(c)
        }
        body.addView(flow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(5) })
    }

    /** Any other line in the sheet (a picker that opens a list) */
    fun line(v: View) { body.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(12) }) }

    fun show(on: Boolean) { view.visibility = if (on) View.VISIBLE else View.GONE }

    fun focusFirst() {
        fun first(g: ViewGroup): View? {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c.visibility != View.VISIBLE) continue
                if (c.isFocusable && c.isSelected) return c
                if (c is ViewGroup) first(c)?.let { return it }
            }
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c.visibility != View.VISIBLE) continue
                if (c.isFocusable) return c
                if (c is ViewGroup) first(c)?.let { return it }
            }
            return null
        }
        first(body)?.requestFocus()
    }

    fun contains(v: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === view) return true; p = p.parent as? View }
        return false
    }

    companion object {
        private const val TAG = "marquee-sheet"
        fun isSheet(v: View): Boolean {
            var p: View? = v
            while (p != null) { if (p.tag == TAG) return true; p = p.parent as? View }
            return false
        }
    }
}

/**
 * One meta line: the parts side by side, 9 dp apart, all on one centre line. The year is white,
 * the rest muted; an IMDb or TMDB score has its number in white; Rotten Tomatoes is red.
 */
class MetaLine(private val ctx: android.content.Context, private val sizeSp: Float = 13f) {
    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // its height is kept while empty, so nothing under it moves
        minimumHeight = (sizeSp * ctx.resources.displayMetrics.scaledDensity * 1.2f).toInt()
    }

    /** [lead]: the first part (a year, "8 films") in white; an episode's running time stays muted */
    fun set(parts: List<String>, lead: Boolean = true) {
        view.removeAllViews()
        parts.filter { it.isNotBlank() }.forEachIndexed { i, p ->
            val t = when {
                i == 0 && lead && p.first().isDigit() -> ctx.label(p, sizeSp, Ui.TEXT, bold = true)
                p.startsWith("🍅") -> ctx.label(p, sizeSp, Ui.RT, bold = true)
                p.startsWith("IMDb ") || p.startsWith("TMDB ") -> ctx.label(SpannableStringBuilder(p).apply {
                    setSpan(ForegroundColorSpan(Ui.TEXT), p.indexOf(' ') + 1, p.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), p.indexOf(' ') + 1, p.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }, sizeSp, Ui.MUTED)
                else -> ctx.label(p, sizeSp, Ui.MUTED)
            }
            view.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = ctx.dp(9) })
        }
    }

    companion object {
        /** "2024 · 2h 46m · PG-13 · IMDb 8.5 · 🍅 92%" from a title's details and its OMDb scores */
        fun of(year: String, runtime: String, cert: String, imdb: String, item: Item?, scoreName: String = "IMDb"): List<String> {
            val o = item?.let { Omdb.known(it.id) }
            return listOf(year, runtime, cert,
                imdb.takeIf { it.isNotEmpty() && it != "null" && Prefs.showImdb }?.let { "$scoreName $it" }.orEmpty(),
                o?.rt?.takeIf { it.isNotEmpty() && Prefs.showRt }?.let { "🍅 $it" }.orEmpty(),
                o?.mc?.takeIf { it.isNotEmpty() && Prefs.showMc }?.let { "Metacritic $it" }.orEmpty())
        }
    }
}

/**
 * The hero on every browse page (Home, Search, Discover): the focused title's art top right, fading
 * into the page, and on the left its logo (or name), one meta line, a two-line plot and the three
 * keys. Every line keeps its height, so the rows under it never move.
 */
class Hero(private val act: AppCompatActivity, private val tmdbScore: Boolean = false) {
    /** Like these: the plot line says why a title is here ("Because you liked Interstellar and Arrival.") */
    var because: String? = null
    private val backdrop = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    /** The art, for the frame's top right corner */
    val art: FrameLayout = FrameLayout(act).apply {
        addView(backdrop, match())
        // the mock-up's fades: navy at the left edge to clear by 55%, and navy at the bottom to clear by 45%
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.22f, 0.55f)) }, match())
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, Color.TRANSPARENT), floatArrayOf(0f, 0.45f)) }, match())
    }
    private val name = act.label("", 34f, bold = true).apply { letterSpacing = 0.18f; isAllCaps = true }
    private val logo = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
    private val meta = MetaLine(act)
    private val plot = act.label("", 14f, lines = 2, reserve = true).apply { setLineSpacing(0f, 1.15f) }
    val keys = act.keyHints("OK" to "Details", "PLAY" to "Play now", "Hold OK" to "Trailer & more")

    val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val head = FrameLayout(act)
        head.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        head.addView(logo, FrameLayout.LayoutParams(act.dp(230), act.dp(64), Gravity.BOTTOM or Gravity.START))
        addView(head, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), act.dp(64)))
        addView(meta.view, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(6) })
        addView(plot, LinearLayout.LayoutParams(act.dp(440), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(6) })
        addView(keys, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(8) })
    }

    private var shown: String? = null
    private var job: Job? = null

    fun clear(hint: String = "") {
        shown = null
        job?.cancel()
        name.text = hint
        logo.visibility = View.INVISIBLE
        name.visibility = View.VISIBLE
        meta.set(emptyList())
        plot.text = ""
        backdrop.setImageDrawable(null)
    }

    /** What the card knows shows at once; runtime, rating and plot come from its details after a short rest */
    fun show(item: Item) {
        if (shown == item.id) return
        shown = item.id
        job?.cancel()
        name.text = item.name
        name.visibility = View.VISIBLE
        logo.visibility = View.INVISIBLE
        val id = item.id.substringBefore(':')
        if (id.startsWith("tt")) logo.load("https://images.metahub.space/logo/medium/$id/img") {
            listener(onSuccess = { _, _ -> if (shown == item.id) { logo.visibility = View.VISIBLE; name.visibility = View.INVISIBLE } })
        }
        backdrop.load(backdropFor(item))
        plot.text = because ?: item.description
        if (item.type == Collections.TYPE) { showCollection(item); return }
        val scoreName = if (tmdbScore) "TMDB" else "IMDb"
        meta.set(MetaLine.of(Session.yearOf(item), "", "", item.rating, item, scoreName) + item.subtitle)
        job = act.lifecycleScope.launch {
            delay(250)
            val m = Session.meta(item.type, item.id) ?: return@launch
            if (shown != item.id) return@launch
            fun paint() {
                meta.set(MetaLine.of(m.optString("releaseInfo", m.optString("year")).takeIf { it != "null" }.orEmpty().ifEmpty { Session.yearOf(item) },
                    m.optString("runtime").takeIf { it != "null" }.orEmpty(), "",
                    if (tmdbScore) item.rating else m.optString("imdbRating").takeIf { it.isNotEmpty() && it != "null" } ?: item.rating, item, scoreName))
            }
            paint()
            Omdb.fetch(item.id) { if (shown == item.id) paint() }
            if (plot.text.isNullOrEmpty()) m.optString("description").takeIf { it.isNotEmpty() && it != "null" }?.let { plot.text = it }
        }
    }

    /** A collection: how many films, their years, and how far you are */
    private fun showCollection(item: Item) {
        meta.set(emptyList())
        job = act.lifecycleScope.launch {
            val films = Collections.films(item.id)
            if (shown != item.id || films.isEmpty()) return@launch
            val s = Collections.standing(films)
            meta.set(listOf("${s.total} films", Collections.years(films)))
            if (plot.text.isNullOrEmpty()) plot.text = Collections.known(item.id)?.description.orEmpty()
        }
    }
}

/**
 * A browse page's layout: the hero's art top right, then down the left from the content edge (92 dp):
 * the page line (if any), the hero, and 12 dp under it the page's rows or grid, to the bottom.
 */
fun PageActivity.browseLayout(line: PageLine?, hero: Hero, body: View, second: View? = null): FrameLayout = FrameLayout(this).apply {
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

/** A fade with its colours at given points (0 to 1) along it, as the mock-up's gradients are drawn */
fun fade(o: GradientDrawable.Orientation, colors: IntArray, at: FloatArray) = GradientDrawable(o, colors).apply {
    if (android.os.Build.VERSION.SDK_INT >= 29) setColors(colors, at)
}

/** A text that says what a page is doing ("Searching…", "Nothing found"): in the hero's place */
fun android.content.Context.statusLabel() = label("", 14f, Ui.MUTED)


/**
 * A row of pills to pick one from (a show's seasons): up to 6 they read "Season 2"; from 7 on they
 * read "S12" and the one under the remote is spelled out, with "16 of 36" after the row. The row
 * scrolls inside its own width and keeps room on every side for the focused pill's ring and grow.
 */
class PillRow(private val ctx: android.content.Context, private val pick: (Int) -> Unit) {
    private val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // room for the focused pill: (grow - 1) x height / 2 + the 2 dp ring, on every side
        setPadding(0, ctx.dp(4), 0, ctx.dp(4))
    }
    private val scroller = hScroll(ctx, row, edge = EDGE)
    private val count = ctx.label("", 11f, Ui.MUTED)
    private var names: List<String> = emptyList()
    private var short: List<String> = emptyList()
    private var chosen = 0
    private val shortened get() = names.size >= SHORT_FROM

    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // the first pill starts at the column's edge: the scroller's fade sits outside it
        addView(scroller, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = -ctx.dp(EDGE) })
        addView(count, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ctx.dp(4) })
    }

    /** [names] spelled out ("Season 16", "Specials"), [short] the same in brief ("S16", "Specials") */
    fun set(names: List<String>, short: List<String>, chosen: Int) {
        this.names = names; this.short = short; this.chosen = chosen
        row.removeAllViews()
        names.forEachIndexed { i, n ->
            row.addView(ctx.chipOf(if (shortened) short[i] else n, 12f).apply {
                setPadding(ctx.dp(11), ctx.dp(4), ctx.dp(11), ctx.dp(4))
                isSelected = i == chosen
                setOnClickListener { pick(i) }
                val grow = onFocusChangeListener
                setOnFocusChangeListener { v, has ->
                    grow?.onFocusChange(v, has)
                    if (shortened) (v as TextView).text = if (has) n else short[i]
                    if (has) { paintCount(i); pick(i) }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = ctx.dp(6) })
        }
        paintCount(chosen)
        row.post { row.getChildAt(chosen)?.let { scroller.scrollTo((it.left - it.width - ctx.dp(6)).coerceAtLeast(0), 0) } }
    }

    fun choose(i: Int) {
        chosen = i
        for (j in 0 until row.childCount) row.getChildAt(j).isSelected = j == i
        paintCount(i)
    }

    /** The chosen pill, for the remote to land on */
    fun chosenView(): View? = row.getChildAt(chosen)

    fun contains(v: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === view) return true; p = p.parent as? View }
        return false
    }

    private fun paintCount(i: Int) {
        count.text = if (shortened) "${i + 1} of ${names.size}" else ""
        count.visibility = if (shortened) View.VISIBLE else View.GONE
    }

    companion object {
        private const val EDGE = 12
        const val SHORT_FROM = 7
    }
}
