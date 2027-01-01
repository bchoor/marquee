package dev.icaruslab.marquee.marquee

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
import androidx.core.content.ContextCompat
import dev.icaruslab.marquee.R
import timber.log.Timber

/** Marquee's look, in one place */
object Ui {
    const val BG = 0xFF0B1026.toInt() // brand navy
    const val SURFACE = 0xFF141A36.toInt()
    const val SURFACE_2 = 0xFF1F2647.toInt()
    const val TEXT = 0xFFF2F3F5.toInt()
    const val MUTED = 0xFFA3A8B3.toInt()
    const val ACCENT = 0xFFF5B544.toInt() // brand gold
    const val PAPER = 0xFFFFE9BF.toInt() // ticket paper: the chosen option, quiet links
    const val GO = 0xFF6FE3BC.toInt()
    const val GO_BG = 0xFF173A30.toInt()
    /** Cautions only, never decoration: far enough from the gold to be told apart */
    const val WARN = 0xFFFF8A3D.toInt()
    const val WARN_BG = 0xFF3A2F1E.toInt()
    /** A source found dead: the red DOWN chip on its card */
    const val DOWN = 0xFFD64545.toInt()
    /** Every button at rest: one see-through grey, the same everywhere (focused buttons turn white) */
    const val BUTTON = 0x7376808A
    /** The main action (Play) and a chosen chip: lighter, with the same see-through */
    const val BUTTON_MAIN = 0x73B4BCC8
    /** A panel over the page, the picture showing through (lists, the quick menu) */
    const val PANEL = 0xB30B1026.toInt()
    /** A side sheet over a list (filters): darker, the picture still showing through */
    const val SHEET = 0xCC0B1026.toInt()
    /** A panel beside an open sheet: almost solid, so the list under it never shows through */
    const val SHEET_PANEL = 0xF50B1026.toInt()
    // the add-on a source came from, one colour each: your own server keeps its green
    const val EMBY = 0xFF2E7D5B.toInt()
    const val DOWNLOADS = 0xFF9A5B12.toInt()
    const val ADDON_NEUTRAL = 0xFF4A5068.toInt()
    // first run's chooser tiles (SetupActivity)
    const val SETUP_STREMIO = 0xFF5B4BB5.toInt()
    const val SETUP_NUVIO = 0xFF1E6E8C.toInt()
    /** The add-ons' chip colours, by place in the add-on order (Settings → Add-ons), cycling */
    val ADDON_PALETTE = intArrayOf(0xFF5B4BB5.toInt(), 0xFF1E6E8C.toInt(), 0xFF2A5FA8.toInt(), 0xFF9A5B12.toInt())
    // the start gate (Who's watching?, PIN, loading), as NuvioTV has them
    const val GATE_BASE = 0xFF121212.toInt()
    const val GATE_ELEVATED = 0xFF1E1E1E.toInt()
    const val GATE_RING = 0x33FFFFFF
    const val GATE_PIN_BOX = 0x1AFFFFFF
    const val GATE_PIN_EDGE = 0x40FFFFFF
    const val GATE_PIN_ERROR_BG = 0xC2311818.toInt()
    const val GATE_PIN_ERROR = 0xFFE35D5D.toInt()
    const val GATE_PIN_ERROR_TEXT = 0xFFFF8E8E.toInt()
    /** A profile's colour when its account gives none, by its place */
    val GATE_PALETTE = intArrayOf(0xFF1E88E5.toInt(), 0xFFE53935.toInt(), 0xFF43A047.toInt(), 0xFF8E24AA.toInt(), 0xFFFB8C00.toInt(), 0xFF00897B.toInt())
    /** How much a focused poster or card grows: little, so it never crowds the row's title */
    const val GROW = 1.04f
    /** How much a focused pill, tab or chip grows */
    const val PILL_GROW = 1.06f

    // ---- Surfaces: nothing outside Ui.kt and Frame.kt picks a colour ----
    /** A pill or tab track at rest (Discover's summary, the tabs) */
    /** The one corner for pills, chips, tabs, tokens and their button groups: a full capsule at any height, so a
     *  pill inside a group's track (same padding all round) always sits concentric with it */
    const val PILL_R = 99
    const val FILL = 0x12FFFFFF
    /** A chip at rest (sheets, season pills, recent searches) */
    const val CHIP = 0x14FFFFFF
    /** A pill or chip with the remote on it (under the white ring) */
    const val FILL_FOCUSED = 0x22FFFFFF
    /** Words that the next key replaces (a search box's last search, selected) */
    const val TEXT_SELECTED = 0x66F5B544
    /** The page behind an open menu */
    const val SCRIM = 0x99000000.toInt()
    /** The deep end of the shade behind words on a card's picture */
    const val CARD_SCRIM = 0xD9000000.toInt()
    /** The menu item with the remote on it */
    const val MENU_FOCUS = 0x33FFFFFF
    /** The shut menu's fade, and the open menu's */
    const val MENU_SHUT = 0xE60B1026.toInt()
    const val MENU_OPEN = 0xFA0B1026.toInt()
    const val MENU_OPEN_MID = 0xEE0B1026.toInt()
    /** The hero art's fade at 22% of its width */
    const val ART_FADE = 0xCC0B1026.toInt()
    /** A list row at rest (episodes, films): the panel's navy */
    const val ROW = 0xB30B1026.toInt()
    /** Rotten Tomatoes red */
    const val RT = 0xFFFF6B5B.toInt()
    /** IMDb's own yellow, for the IMDb chip on a collection's films (mock A2) */
    const val IMDB = 0xFFF5C518.toInt()
    /** Metacritic's green, for its MC chip */
    const val MC = 0xFF66CC33.toInt()
    /** Small words on a white (focused) pill: "· Your copy · 4K DV" */
    const val SUB_ON_WHITE = 0xFF5A6080.toInt()
    /** Title pages: the header icons, the sources panel and the left column */
    const val TITLE_ICON = 34
    const val PANEL_W = 420
    const val PANEL_W_BESIDE = 400
    const val PANEL_MARGIN = 16
    const val TITLE_LEFT_W = 408
    /** A collection (mock A2): the films' list, from the page line down, and the narrower sources panel */
    const val COLL_LIST_W = 510
    /** A collection's banner (mock A3): its artwork, shown while the first film is chosen */
    const val COLL_BANNER_H = 124
    const val COLL_LIST_BOTTOM = 28
    const val COLL_PANEL_W = 330
    /** The movie page (mock 2026-11-28): a wider left column under a 16:9 banner, a narrower sources panel */
    const val TITLE_LEFT_W_MOVIE = 456
    const val PANEL_W_MOVIE = 380
    // shorter than 16:9 (was 256) so the story, the people, the buttons and the whole cast row fit on screen
    // above the TV's safe bottom edge
    const val MOVIE_BANNER_H = 128
    /** Thumbs up (green) and thumbs down (red), filled while set */
    const val THUMB_UP = GO
    const val THUMB_DOWN = 0xFFFF5A5A.toInt()
    /** The same thumbs, muted, beside a poster's rating */
    const val THUMB_UP_MUTED = 0xFF3E7A52.toInt()
    const val THUMB_DOWN_MUTED = 0xFF8A3A3A.toInt()
    /** The watched eye beside a poster's rating: blue, so a title you have seen reads as seen */
    const val WATCHED_MUTED = 0xFF4C8DDB.toInt()
    /** Genre chips on the meta line: text and a soft fill per genre family */
    val CHIP_WARM = 0xFFF0C49A.toInt() to 0x33D9894A
    val CHIP_PLUM = 0xFFE3B8D9.toInt() to 0x33B0609E
    val CHIP_TEAL = 0xFFA9E3D6.toInt() to 0x3349B39E
    val CHIP_INDIGO = 0xFFC0C4F5.toInt() to 0x336670D9
    val CHIP_SLATE = 0xFFB7CCE6.toInt() to 0x33557A9E
    val CHIP_PLAIN = MUTED to 0x1FFFFFFF
    /** Title pages: the poster in the header, and the left column's top and bottom */
    const val TITLE_POSTER_W = 92
    const val TITLE_POSTER_H = 138
    const val TITLE_TOP = 18
    const val TITLE_BOTTOM = 16
    /** The picture under a title page: navy on the left, clearing to the right, and navy at the bottom */
    val TITLE_FADE = intArrayOf(BG, 0xF00B1026.toInt(), 0x990B1026.toInt(), 0x330B1026, 0x550B1026)
    val TITLE_FADE_AT = floatArrayOf(0f, 0.30f, 0.52f, 0.75f, 1f)
    const val TITLE_FADE_BOTTOM = 0xCC0B1026.toInt()
    /** The foot of a collection's banner, under its words (mock A3) */
    const val BANNER_FADE = 0xF20B1026.toInt()
    /** Long words on a title page (a plot), and a show's short description */
    const val DESC = 0xFFDFE2EA.toInt()
    const val SDESC = 0xFFD5D8E0.toInt()
    /** A progress bar's track: under a collection's header, and on an episode's picture */
    const val TRACK = 0x22FFFFFF
    /** Loading bars (skeletons) */
    const val SKELETON = 0x1AFFFFFF
    const val TRACK_ON_PICTURE = 0x33FFFFFF
    /** Source cards: the picture pills, the tags, and your own copy's green card */
    const val HDR = 0xFF7FB2FF.toInt()
    const val SDR_PILL = 0x22FFFFFF
    const val TAG = 0x1AFFFFFF
    const val TAG_STRONG = 0x2AFFFFFF
    const val IMAX = 0xFF7B5CFF.toInt()
    const val EMBY_CARD_END = 0xFF14302A.toInt()
    const val EMBY_CARD_LINE = 0x556FE3BC
    // ---- Live TV, Settings and the splash (moved here from their screens) ----
    const val LIVE_SEE_2 = 0x990B1026.toInt()
    const val ON_WHITE_ACCENT = 0xFF6B4A00.toInt()
    const val LIVE_RED = 0xFFE5484D.toInt()
    const val LIVE_CHIP = 0x24FFFFFF
    const val LIVE_BAR_ON = 0xFFD9DCE6.toInt()
    const val LIVE_BAR = 0x2EFFFFFF
    const val NOTE_ON_WHITE = 0xFF41475E.toInt()
    const val HERO_TRACK = 0x40FFFFFF
    const val SETTINGS_RAIL = 0xFF0E1430.toInt()
    const val SWITCH_OFF = 0xFF3A4166.toInt()
    const val KNOB_OFF = 0xFFCFD3DE.toInt()
    const val DASH = 0x30FFFFFF
    const val NAVY_CLEAR = 0x000B1026
    const val GUIDE_EMPTY = 0x0AFFFFFF
    const val CLEAR = 0x00000000
    const val CHIP_EDGE = 0x47FFFFFF // a count chip's thin outline at rest
    /** The quick menu's line */
    const val QUICK_LINE = 0x22FFFFFF

    // ---- The frame, in dp (the TVs draw apps at 960 x 540 dp) ----
    /** The side menu, shut and open */
    const val RAIL = 76
    const val RAIL_OPEN = 230
    /** Where every page's content starts, left */
    const val EDGE = 92
    /** The page line: its top, height and right margin */
    const val LINE_TOP = 14
    const val LINE_H = 32
    const val LINE_END = 29
    /** The hero's top, without and with a page line, and its width */
    const val HERO_TOP = 18
    const val HERO_TOP_LINE = 58
    /** Like these: the picked titles' line, and the hero under it */
    const val SECOND_TOP = 52
    const val SECOND_H = 28
    const val HERO_TOP_SECOND = 92
    const val HERO_W = 480
    /** The hero art: 68% of the width, half the height (56% under a page line) */
    const val ART_W = 653
    const val ART_H = 270
    const val ART_H_LINE = 302
    /** Rows and grids start this far under the hero's key hints */
    const val ROWS_GAP = 12
    /** The filter sheet's width */
    const val SHEET_W = 330

    /** A source card's chip: your own server's green, else a palette colour by the add-on's place in the add-on order */
    fun addonColorAt(addonId: String, local: Boolean): Int {
        if (local) return EMBY
        val rank = Prefs.addonRank(addonId)
        return if (rank == Int.MAX_VALUE) ADDON_NEUTRAL else ADDON_PALETTE[rank % ADDON_PALETTE.size]
    }

    fun addonColor(name: String): Int = when {
        name.contains("emby", true) || name.contains("jellyfin", true) -> EMBY
        name.contains("download", true) -> DOWNLOADS
        else -> ADDON_NEUTRAL
    }
}

/**
 * One key hint, the app's only way to name a key:
 * the key as a small grey chip, then what it does. [key] "PLAY" draws the remote's ▶ key, "BACK" a chevron.
 */
fun Context.keyHint(key: String, verb: String): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    val chip: View = when (key) {
        // the remote's Back key: a chevron and its name
        "BACK" -> LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(3), dp(6), dp(3))
            background = round(Ui.BUTTON, 6, context)
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_mq_back); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) },
                LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(3) })
            addView(context.label("Back", 10f, Color.WHITE, bold = true))
        }
        "PLAY" -> ImageView(context).apply {
            setImageResource(R.drawable.ic_mq_play)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setPadding(dp(6), dp(3), dp(6), dp(3))
            background = round(Ui.BUTTON, 6, context)
        }
        else -> context.label(key, 10f, Color.WHITE, bold = true).apply {
            setPadding(dp(6), dp(3), dp(6), dp(3))
            background = round(Ui.BUTTON, 6, context)
        }
    }
    addView(chip, if (key == "PLAY") LinearLayout.LayoutParams(dp(24), dp(18)) else LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    addView(context.label(verb, 11f, Ui.MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
}

/** A line of key hints, as under every hero: OK Details · ▶ Play now · Hold OK Trailer & more */
fun Context.keyHints(vararg hints: Pair<String, String>): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    hints.forEachIndexed { i, (k, v) ->
        addView(context.keyHint(k, v), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = dp(14) })
    }
}

/** What isn't ready yet: the same gold chip everywhere (Settings rows, Download on an episode) */
fun Context.soonChip() = badge("SOON", Badge.WARN)

/** The add-on a source came from, as a coloured chip (your own server green, the others a palette) */
fun Context.addonChip(name: String) = label(name.uppercase(), 10f, Color.WHITE, bold = true).apply {
    letterSpacing = 0.08f
    background = round(Ui.addonColor(name), 4, this@addonChip)
    setPadding(dp(6), dp(2), dp(6), dp(2))
}

/**
 * One step through a list of [n] rows from [i] ([by] -1 up, +1 down). Past an end, a fresh press goes round to the
 * other end; a held key ([held]: a repeat) stops there, so holding ▼ runs to the bottom and waits for a new press.
 */
fun listStep(i: Int, n: Int, by: Int, held: Boolean): Int {
    if (n <= 0) return i
    val to = i + by
    return when {
        to in 0 until n -> to
        held -> i.coerceIn(0, n - 1)
        else -> (to + n) % n
    }
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Int): Int = context.dp(v)

fun round(color: Int, radiusDp: Int, ctx: Context, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = ctx.dp(radiusDp).toFloat()
    if (stroke > 0) setStroke(ctx.dp(stroke), strokeColor)
}

/**
 * A line or block of words. [reserve]: it always takes the height of all its [lines], even when the
 * words are shorter or empty, so text that changes with the remote (a poster's plot, a hero title)
 * never moves what sits under it up and down.
 */
fun Context.label(text: CharSequence = "", sizeSp: Float = 14f, color: Int = Ui.TEXT, bold: Boolean = false, lines: Int = 1, reserve: Boolean = false) = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color)
    if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    if (reserve && lines > 0) setLines(lines)
    includeFontPadding = false
    // a glyph from a fallback font (★, 🍅) never makes its line taller, so texts side by side share one baseline
    if (android.os.Build.VERSION.SDK_INT >= 28) isFallbackLineSpacing = false
}

/**
 * Grey bars where words are still loading. One bar per line; the last is shorter.
 */
class Skeleton(private val lines: Int, private val lineH: Float, private val radius: Float) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Ui.SKELETON }
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        for (i in 0 until lines) {
            val top = b.top + i * lineH + lineH * 0.2f
            val w = if (i == lines - 1 && lines > 1) b.width() * 0.6f else b.width().toFloat()
            c.drawRoundRect(b.left.toFloat(), top, b.left + w, top + lineH * 0.6f, radius, radius, paint)
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** Shows [lines] skeleton bars while [loading] (its words empty), else its words; the height never changes */
fun TextView.skeleton(loading: Boolean, lines: Int) {
    background = if (loading) Skeleton(lines, lineHeight.toFloat(), context.dp(3).toFloat()) else null
    contentDescription = if (loading) "skeleton" else null
}

/** Debug builds only: a test knob set with `adb shell setprop debug.marquee.<name> <value>` ("" when unset) */
fun debugProp(name: String): String {
    if (!dev.icaruslab.marquee.BuildConfig.DEBUG) return ""
    return try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.marquee.$name") as String
    } catch (err: Exception) { LogFile.failed("Ui.debugProp", err); "" } // why: debug knob unreadable: treated as unset
}

/** A tag: on a source card (WEB, REMUX, IN YOUR LIBRARY), and the SOON chip. One shape, the colour says what it is */
fun Context.badge(text: String, kind: Badge) = label(text, 9f, bold = true).apply {
    letterSpacing = 0.04f
    val (fg, bg) = when (kind) {
        Badge.TAG -> Ui.TEXT to Ui.TAG
        Badge.STRONG -> Ui.TEXT to Ui.TAG_STRONG
        Badge.ON_ART -> Ui.TEXT to Ui.CARD_SCRIM
        Badge.LIB -> Ui.BG to Ui.GO
        Badge.IMAX -> Color.WHITE to Ui.IMAX
        Badge.SOLID -> Ui.BG to Ui.PAPER
        Badge.WARN -> Ui.WARN to Ui.WARN_BG
        Badge.GOLD -> Ui.BG to Ui.ACCENT
        Badge.GO -> Ui.GO to Ui.GO_BG
        Badge.EXTENDED -> 0xFF1A1030.toInt() to 0xFFC79BFF.toInt()
        Badge.THEATRICAL -> 0xFF0B2622.toInt() to 0xFF5FD6C8.toInt()
        Badge.CUT -> Ui.BG to Ui.ACCENT
        Badge.IMDB -> Color.BLACK to Ui.IMDB
        Badge.MC -> Color.BLACK to Ui.MC
        Badge.DOWN -> Color.WHITE to Ui.DOWN
    }
    setTextColor(fg)
    background = round(bg, 3, this@badge)
    setPadding(dp(4), dp(1), dp(4), dp(1))
}

/** Grows a little and gets a white ring when the remote is on it (Netflix-style focus) */
/**
 * The one focus card: fill, ring and clip are one rounded shape of [radiusDp], so the ring sits on
 * the card's own edge; the ring is 3 dp white over everything (accent while OK is held), and the card grows by [Ui.GROW].
 * [fill] is the card at rest, [focusFill] under the remote (a cast card fills only when focused).
 */
fun View.focusCard(radiusDp: Int, fill: Int, focusFill: Int = fill) {
    val ctx = context
    background = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), round(focusFill, radiusDp, ctx))
        addState(intArrayOf(), round(fill, radiusDp, ctx))
    }
    foreground = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), round(Ui.CLEAR, radiusDp, ctx, 3, Ui.ACCENT))
        addState(intArrayOf(android.R.attr.state_focused), round(Ui.CLEAR, radiusDp, ctx, 3, android.graphics.Color.WHITE))
        addState(intArrayOf(), round(Ui.CLEAR, radiusDp, ctx))
    }
    clipToOutline = true
    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
    focusGrow(Ui.GROW)
}

fun View.focusGrow(scale: Float = 1.06f) {
    isFocusable = true
    isClickable = true
    setOnFocusChangeListener { v, has ->
        if (has) v.unclipParents()
        v.brighten(has)
        v.animate().scaleX(if (has) scale else 1f).scaleY(if (has) scale else 1f).setDuration(120).start()
        v.elevation = if (has) v.dp(6).toFloat() else 0f
    }
}

/**
 * The card on the remote gets a touch brighter. Drawn through a hardware layer only while focused.
 */
fun View.brighten(on: Boolean) {
    if (!on) { setLayerType(View.LAYER_TYPE_NONE, null); return }
    val k = 1.08f
    val m = android.graphics.ColorMatrix(floatArrayOf(
        k, 0f, 0f, 0f, 0f,
        0f, k, 0f, 0f, 0f,
        0f, 0f, k, 0f, 0f,
        0f, 0f, 0f, 1f, 0f))
    setLayerType(View.LAYER_TYPE_HARDWARE, android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(m) })
}

/**
 * Lets a focused view grow past its parents' edges instead of being cut off, up to the nearest list
 * or scrolling row: that one keeps clipping, so what scrolls past a panel's edge is cut off there and
 * never drawn over the background (scrollers leave padding for the focus to grow into).
 */
fun View.unclipParents() {
    var p = parent
    while (p is ViewGroup) {
        if (p is android.widget.ScrollView || p is android.widget.HorizontalScrollView || p is androidx.recyclerview.widget.RecyclerView) break
        p.clipChildren = false
        p.clipToPadding = false
        p = p.parent
    }
}

/**
 * The one way to make a scroller.
 * Every scroller clips to its own edges, whatever its parents do, so what scrolls out of it is never
 * drawn behind another panel (a focused view unclips its parents, which used to let rows spill).
 * Rows fade out at both edges, and the fade is also the margin a focused item is scrolled to,
 * so the pill or card on the remote is always whole and never sliced at the edge.
 */
fun <T : View> T.clipsOwnEdges(): T = apply {
    outlineProvider = android.view.ViewOutlineProvider.BOUNDS
    clipToOutline = true
    // its own edge is the only cut: a focused card may grow past its slot (the row's clipChildren
    // used to slice the grown poster flat at its top and right)
    if (this is ViewGroup) { clipChildren = false; clipToPadding = false }
}

/**
 * A sideways row of chips or pills; [edge] is the fade and the room kept for the focused one.
 * The fade covers the whole edge, padding included: Android draws a fading edge inside the padding by default,
 * which left the padding strip past it unfaded (a chip cut off at the scroller's edge).
 */
fun hScroll(ctx: Context, content: View, edge: Int = 24): android.widget.HorizontalScrollView = object : android.widget.HorizontalScrollView(ctx) {
    override fun isPaddingOffsetRequired() = true
    override fun getLeftPaddingOffset() = -paddingLeft
    override fun getRightPaddingOffset() = paddingRight
}.apply {
    isHorizontalScrollBarEnabled = false
    clipToPadding = false
    isHorizontalFadingEdgeEnabled = true
    setFadingEdgeLength(dp(edge))
    setPadding(dp(edge), paddingTop, dp(edge), paddingBottom)
    addView(content)
}.clipsOwnEdges()

/** An up-and-down scroller */
fun vScroll(ctx: Context, content: View) = android.widget.ScrollView(ctx).apply {
    isVerticalScrollBarEnabled = false
    addView(content)
}.clipsOwnEdges()

/**
 * Rows the remote moves through by index, not by Android focus (Live TV's panes, guide and Down row). Each repaint
 * hands over every row again with what it shows; only rows whose [add] `shows` changed are built again (swapIn),
 * so moving the remote one row redraws two rows, not the list. The pane scrolls so the remote's row is always
 * whole on screen, with one row's room past it, before the frame is drawn. The one way such a pane scrolls.
 * Use: [clear], [add] each row (focus = true on the remote's), put [view] in the layout, then [show].
 */
class PaneList(ctx: Context, private val name: String, private val horizontal: Boolean = false) {
    /** One row: [key] says which row it is, [shows] holds everything it draws (compared with ==), [build] draws it */
    private class Row(val key: Any, val shows: Any, val lp: ViewGroup.MarginLayoutParams, val build: () -> View)
    private var shown = listOf<Row>()
    private val next = ArrayList<Row>()
    private var at = -1
    private var nextAt = -1

    private val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            object : androidx.recyclerview.widget.RecyclerView.ViewHolder(FrameLayout(parent.context)) {}
        override fun onBindViewHolder(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, pos: Int) {
            val r = shown[pos]
            h.bound(r.shows) {
                val box = h.itemView as FrameLayout
                box.layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(r.lp)
                box.removeAllViews() // why: this one row changed; its holder takes the new drawing
                box.addView(r.build(), FrameLayout.LayoutParams(if (horizontal) r.lp.width else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
    }

    val view: androidx.recyclerview.widget.RecyclerView = androidx.recyclerview.widget.RecyclerView(ctx).apply {
        layoutManager = androidx.recyclerview.widget.LinearLayoutManager(ctx,
            if (horizontal) androidx.recyclerview.widget.RecyclerView.HORIZONTAL else androidx.recyclerview.widget.RecyclerView.VERTICAL, false)
        adapter = this@PaneList.adapter
        itemAnimator = null
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
        // the pane never takes the remote's keys: its owner moves the index
        isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }.clipsOwnEdges()

    fun clear() { next.clear(); nextAt = -1 }

    fun add(key: Any, shows: Any, lp: ViewGroup.MarginLayoutParams = if (horizontal) LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT), focus: Boolean = false, build: () -> View) {
        if (focus) nextAt = next.size
        next += Row(key, shows, lp, build)
    }

    /** After the rows are in: changes only the rows that changed, and scrolls to the remote's row once laid out, before drawing */
    fun show() {
        val old = shown
        shown = next.toList(); at = nextAt
        adapter.swapIn(old, shown, Row::key) { a, b -> a.shows == b.shows }
        // every row the remote stood on is brought into view in turn, even when several key presses land in one frame
        // (each scroll moves the rows at once, so the last one decides what is drawn)
        stops += at
        if (pending != null) return
        var tries = 10
        pending = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                while (stops.isNotEmpty()) {
                    at = stops.first()
                    if (!scroll() && --tries > 0) return false
                    stops.removeAt(0)
                }
                if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(this)
                pending = null
                return true
            }
        }.also { view.viewTreeObserver.addOnPreDrawListener(it) }
    }
    private val stops = ArrayList<Int>()
    private var pending: android.view.ViewTreeObserver.OnPreDrawListener? = null

    /** True when the remote's row is in place (scrolled now, in this frame); false when it is not laid out yet */
    private fun scroll(): Boolean {
        if (at < 0 || at >= shown.size) return true
        val lm = view.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        val size = if (horizontal) view.width - view.paddingLeft - view.paddingRight else view.height - view.paddingTop - view.paddingBottom
        if (size <= 0) return true
        val start = if (horizontal) view.paddingLeft else view.paddingTop
        var a = 0; var b = 0
        for (pass in 0 until 3) {
            // not laid out yet (off screen): bring it in, and measure it on the next pass
            val f = lm.findViewByPosition(at) ?: run { lm.scrollToPositionWithOffset(at, if (at > lm.findLastVisibleItemPosition()) size / 2 else 0); return false }
            val m = f.layoutParams as ViewGroup.MarginLayoutParams
            a = (if (horizontal) lm.getDecoratedLeft(f) - m.leftMargin else lm.getDecoratedTop(f) - m.topMargin) - start
            b = (if (horizontal) lm.getDecoratedRight(f) + m.rightMargin else lm.getDecoratedBottom(f) + m.bottomMargin) - start
            val room = minOf(b - a, size / 4)
            var by = 0
            if (a - room < 0) by = a - room
            if (b + room > size) by = b + room - size
            if (by == 0 || !(if (horizontal) view.canScrollHorizontally(by) else view.canScrollVertically(by))) break
            // a RecyclerView scrolls at once (its rows move in this call), so the row is measured again straight away
            if (horizontal) view.scrollBy(by, 0) else view.scrollBy(0, by)
        }
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) {
            val loc = IntArray(2).also { view.getLocationOnScreen(it) }
            val screen = if (horizontal) view.resources.displayMetrics.widthPixels else view.resources.displayMetrics.heightPixels
            val s0 = (if (horizontal) loc[0] else loc[1]) + start
            val top = s0 + a; val bottom = s0 + b
            val whole = top >= s0 && bottom <= s0 + size && top >= 0 && bottom <= screen
            Timber.tag("MarqueePane").i("pane $name row ${at + 1} of ${shown.size}: $top-$bottom in $s0-${s0 + size} of $screen, whole $whole")
        }
        return true
    }
}

/**
 * Debug builds: the fit check. [delayMs] after it is laid out (data in),
 * logs the lowest focusable view of [root] against the safe bottom (screen − 16 dp): tag MarqueeFit, "ok true|false".
 */
fun fitCheck(name: String, root: View, delayMs: Long = 4000) {
    if (!dev.icaruslab.marquee.BuildConfig.DEBUG) return
    root.postDelayed({
        val d = root.resources.displayMetrics.density
        val safe = root.resources.displayMetrics.heightPixels - (16 * d).toInt()
        var low = 0; var who = ""
        val at = IntArray(2)
        fun walk(v: View) {
            if (!v.isShown) return
            // a list scrolls its own items: only its frame has to fit
            val list = v is androidx.recyclerview.widget.RecyclerView || v is android.widget.ScrollView
            if (v.isFocusable || (list && v.hasFocusable())) { v.getLocationOnScreen(at); val b = at[1] + v.height; if (b > low) { low = b; who = v.contentDescription?.toString() ?: v.javaClass.simpleName } }
            if (v is ViewGroup && !list) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        Timber.tag("MarqueeFit").i("fit $name lowest ${(low / d).toInt()} dp ($who), safe ${(safe / d).toInt()} dp, ok ${low <= safe}")
    }, delayMs)
}

/** Debug builds: where a focused row of a scrolling pane landed, for the pane test (tools/screens/tests/pane-scroll.sh) */
fun paneSeen(name: String, v: View, index: Int, count: Int) {
    if (!dev.icaruslab.marquee.BuildConfig.DEBUG) return
    // after the scroll has settled (a ScrollView glides to a focused row): only if the row still has the remote
    v.postDelayed({
        if (!v.hasFocus()) return@postDelayed
        val loc = IntArray(2).also { v.getLocationOnScreen(it) }
        val sh = v.resources.displayMetrics.heightPixels
        Timber.tag("MarqueePane").i("pane $name row ${index + 1} of $count: ${loc[1]}-${loc[1] + v.height} of $sh, whole ${loc[1] >= 0 && loc[1] + v.height <= sh}")
    }, 400)
}

/**
 * Every sideways row of cards scrolls one way: the row moves only when the
 * focused card would leave it, and then just enough to show that card whole plus a third of the next one, so
 * Left/Right never makes the row jump and the card under the remote is always whole.
 */
class CardRowLayout(ctx: Context) : androidx.recyclerview.widget.LinearLayoutManager(ctx, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false) {
    /** The card the remote went to, measured once the row is laid out again */
    private var target: View? = null

    /**
     * The row's only scroll. It is worked out after the next layout, from where the cards then are: at the moment the
     * remote moves, the card it left is still open and the new one not yet, so their places are not the ones drawn.
     */
    override fun requestChildRectangleOnScreen(parent: androidx.recyclerview.widget.RecyclerView, child: View, rect: android.graphics.Rect,
                                               immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        val waiting = target != null
        target = child
        if (waiting) return true
        // the next layout keeps the row where it is: left alone, LinearLayoutManager lays the row out from the focused
        // card's spot before the layout, and when the card on its left was open (the remote moving right) that spot is
        // an open card's width too far right, so every card before it slid right (back to the row's start)
        val first = findFirstVisibleItemPosition()
        findViewByPosition(first)?.let { scrollToPositionWithOffset(first, getDecoratedLeft(it) - parent.paddingLeft) }
        parent.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (parent.viewTreeObserver.isAlive) parent.viewTreeObserver.removeOnPreDrawListener(this)
                val c = target ?: return true
                target = null
                if (c.parent !== parent) return true
                // a third of a resting card stays in view past the card: the narrowest card is a resting one
                val peek = (0 until parent.childCount).minOf { parent.getChildAt(it).width } / 3
                val start = parent.paddingLeft
                val end = parent.width - parent.paddingRight
                val dx = when {
                    c.left - peek < start -> c.left - peek - start
                    c.right + peek > end -> c.right + peek - end
                    else -> 0
                }
                if (dx != 0) parent.scrollBy(dx, 0)
                return true
            }
        })
        return true
    }
}

/** A list or row of cards */
/**
 * Every list's scroller. A list never holds the remote itself, only its cards do: RecyclerView is
 * focusable by default, and with no card laid out Android parked the remote on the bare list, where it shows nowhere.
 */
fun scrollList(ctx: Context) = androidx.recyclerview.widget.RecyclerView(ctx).clipsOwnEdges().apply { isFocusable = false }

/**
 * A round icon button that opens into a pill with its name while the remote is on it ("Trailer",
 * "Add to My List"), and closes back to a circle when the remote moves on.
 * The name is its contentDescription, so a button that changes ("On My List") says so.
 */
/** Debug builds (tools/screens/fold.sh): while [from] is set, views that ask for a layout say who asked, and why */
object LayoutWatch {
    var from = 0L
    fun note(who: String) {
        if (from == 0L) return
        val why = Throwable().stackTrace.drop(2).firstOrNull { it.className.startsWith("dev.icaruslab.marquee") }?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        Timber.tag("Marquee").i("fold: $who asks for layout at +${android.os.SystemClock.uptimeMillis() - from} ms from $why")
    }
}

class IconPill(ctx: Context, private val sizePx: Int, nameSp: Float = 13f) : androidx.appcompat.widget.AppCompatImageView(ctx) {
    override fun requestLayout() {
        if (dev.icaruslab.marquee.BuildConfig.DEBUG && LayoutWatch.from > 0 && !isLayoutRequested) LayoutWatch.note("pill '${contentDescription}' open=$open")
        super.requestLayout()
    }
    private var open = 0f
    private var anim: android.animation.ValueAnimator? = null
    private val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, nameSp, ctx.resources.displayMetrics)
        typeface = Typeface.DEFAULT_BOLD
    }
    /** Smaller muted words after the name ("· Your copy · 4K DV") */
    var sub: String = ""
        set(v) { field = v; if (open > 0f) { requestLayout(); invalidate() } }
    /** The gold SOON chip after the name (Download on an episode) */
    var soon = false
    /** The name's colour on the focused pill: navy on white, or the lit colour's own (see [lit]) */
    var focusedText = Ui.BG
    private val subPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, nameSp * 0.82f, ctx.resources.displayMetrics)
    }
    private val chipPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 8f, ctx.resources.displayMetrics)
        typeface = Typeface.DEFAULT_BOLD
    }
    private val gap get() = sizePx * 0.18f
    private val chipW get() = if (soon) chipPaint.measureText("SOON") + gap * 2 else 0f
    private val subText get() = if (sub.isEmpty()) "" else " · $sub"
    private val name get() = contentDescription?.toString().orEmpty()
    private val extra get() = if (name.isEmpty()) 0 else (text.measureText(name) + subPaint.measureText(subText) + (if (soon) chipW + gap else 0f) + sizePx * 0.45f).toInt()

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        anim?.cancel()
        val to = if (gainFocus) 1f else 0f
        // already there (the chosen film's buttons move to the next film with the remote still on Play): nothing to animate
        if (open == to) { anim = null; invalidate(); return }
        anim = android.animation.ValueAnimator.ofFloat(open, to).apply {
            duration = 160
            addUpdateListener {
                val wide = widthAt(open)
                open = it.animatedValue as Float
                // a new layout only when the pill's width changes; the name's fade alone is a redraw
                if (widthAt(open) != wide) requestLayout()
                invalidate()
            }
            start()
        }
    }

    private fun widthAt(o: Float) = sizePx + (extra * o).toInt()

    // a new name ("Add to My List" to "Remove from My List") resizes an open pill
    override fun setContentDescription(contentDescription: CharSequence?) {
        super.setContentDescription(contentDescription)
        if (open > 0f) { requestLayout(); invalidate() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(widthAt(open), sizePx)
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        // the icon stays in the circle on the left; the name fades in to its right
        canvas.save()
        canvas.translate(-(width - sizePx) / 2f, 0f)
        super.onDraw(canvas)
        canvas.restore()
        if (open <= 0f || name.isEmpty()) return
        text.color = if (isFocused) focusedText else Color.WHITE
        text.alpha = (255 * open).toInt()
        val y = height / 2f - (text.descent() + text.ascent()) / 2f
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        var x = sizePx * 0.92f
        canvas.drawText(name, x, y, text)
        x += text.measureText(name)
        if (subText.isNotEmpty()) {
            subPaint.color = if (isFocused) Ui.SUB_ON_WHITE else Ui.MUTED
            subPaint.alpha = (255 * open).toInt()
            canvas.drawText(subText, x, y, subPaint)
            x += subPaint.measureText(subText)
        }
        if (soon) {
            x += gap
            val h = chipPaint.textSize + gap
            val top = height / 2f - h / 2f
            chipPaint.color = Ui.WARN_BG; chipPaint.alpha = (255 * open).toInt()
            canvas.drawRoundRect(x, top, x + chipW, top + h, gap, gap, chipPaint)
            chipPaint.color = Ui.WARN; chipPaint.alpha = (255 * open).toInt()
            canvas.drawText("SOON", x + gap, height / 2f - (chipPaint.descent() + chipPaint.ascent()) / 2f, chipPaint)
        }
        canvas.restore()
    }
}

/** A round icon button (Back, Trailer…) that shows its name as a pill when focused */
fun Context.iconButton(icon: Int, name: String, sizeDp: Int = 40, bg: Int = Ui.BUTTON, nameSp: Float = 13f): IconPill = IconPill(this, dp(sizeDp), nameSp).apply {
    setImageResource(icon)
    contentDescription = name
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    val pad = dp(sizeDp / 4)
    setPadding(pad, pad, pad, pad)
    background = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, sizeDp, this@iconButton))
        addState(intArrayOf(), round(bg, sizeDp, this@iconButton))
    }
    imageTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, Color.WHITE))
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    focusGrow(1.06f)
}

/**
 * A round icon button that stays coloured while it is on (thumbs up green, thumbs down red): [fill]
 * paints it at rest and focused, with the white ring when the remote is on it, so the colour never
 * hides under the focus. [fill] null puts it back to the plain white-when-focused button.
 */
fun IconPill.lit(fill: Int?, fg: Int = Ui.BG, sizeDp: Int = Ui.TITLE_ICON, bg: Int = Ui.BUTTON) {
    if (fill == null) {
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, sizeDp, context))
            addState(intArrayOf(), round(bg, sizeDp, context))
        }
        imageTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, Color.WHITE))
        focusedText = Ui.BG
    } else {
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(fill, sizeDp, context, 2, Color.WHITE))
            addState(intArrayOf(), round(fill, sizeDp, context))
        }
        imageTintList = android.content.res.ColorStateList.valueOf(fg)
        focusedText = fg
    }
    invalidate()
}

/** A button with an icon and a word under or beside it */
fun Context.pillButton(icon: Int?, text: String, primary: Boolean = false, sub: String? = null): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(16), dp(10), dp(18), dp(10))
    // only the focused button is white, so the remote's spot is never in doubt; the main action is a lighter grey
    val normal = if (primary) Ui.BUTTON_MAIN else Ui.BUTTON
    background = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, 8, this@pillButton, 3, Ui.ACCENT))
        addState(intArrayOf(), round(normal, 8, this@pillButton))
    }
    val fg = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, Color.WHITE))
    if (icon != null) addView(ImageView(context).apply {
        setImageResource(icon)
        imageTintList = fg
        isDuplicateParentStateEnabled = true
    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
    val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
    // one line that is never cut short: the button grows with its word ("Play" to "Resume S1 · E4")
    words.addView(context.label(text, 15f, bold = true, lines = 0).apply { isSingleLine = true; setTextColor(fg); isDuplicateParentStateEnabled = true },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    if (sub != null) words.addView(context.label(sub, 10f, bold = true, lines = 0).apply { isSingleLine = true; ellipsize = null; setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(0xFF3A3F48.toInt(), if (primary) 0xFFD5D8E0.toInt() else Ui.MUTED))); isDuplicateParentStateEnabled = true; tag = "sub" },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    addView(words)
    focusGrow(1.04f)
}

fun frame(ctx: Context) = FrameLayout(ctx)

fun match() = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

/** Stremio's poster service: a landscape picture for any IMDb title */
fun backdropFor(item: Item): String = item.background.ifEmpty {
    if (item.id.startsWith("tt")) "https://images.metahub.space/background/medium/${item.id.substringBefore(':')}/img" else item.poster
}

fun icon(ctx: Context, res: Int) = ContextCompat.getDrawable(ctx, res)

@Suppress("unused") private val keep = R.drawable.ic_mq_play

/**
 * The state icons, in one place. Every screen asks here, so each state has one picture app-wide. Stock Material shapes:
 * My List = bookmark_add / bookmark_added, Watched = visibility (an eye), Play = play_arrow, Resume = resume,
 * Play from the start = restart_alt, Replace your copy = swap_horiz.
 * The two toggles read from the icon alone: off is the outline shape in grey, on is the
 * filled shape in its colour (My List the accent, Watched green), and the name says the state.
 */
object Icons {
    val PLAY = R.drawable.ic_mq_play
    val RESUME = R.drawable.ic_mq_resume
    /** The My List page (side menu, Live TV menu): a page link, not the toggle */
    val MY_LIST = R.drawable.ic_mq_bookmark
    val RESTART = R.drawable.ic_mq_restart
    val REPLACE = R.drawable.ic_mq_swap
    fun play(resume: Boolean) = if (resume) RESUME else PLAY

    /** A toggle's look in one state: its icon, the icon's colour at rest, and its name */
    data class Toggle(val icon: Int, val tint: Int, val name: String, val iconName: String)
    fun myList(on: Boolean) = if (on) Toggle(R.drawable.ic_mq_list_on, Ui.ACCENT, "On My List", "ic_mq_list_on")
        else Toggle(R.drawable.ic_mq_list_off, Ui.MUTED, "My List", "ic_mq_list_off")
    fun watched(on: Boolean) = if (on) Toggle(R.drawable.ic_mq_watched_on, Ui.GO, "Watched", "ic_mq_watched_on")
        else Toggle(R.drawable.ic_mq_watched_off, Ui.MUTED, "Mark as watched", "ic_mq_watched_off")
}

/** Paints a round toggle button in [t]'s state: its icon in its colour at rest, navy on the white focused pill */
fun IconPill.show(t: Icons.Toggle) {
    lit(null)
    setImageResource(t.icon)
    imageTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, t.tint))
    contentDescription = t.name
    if (LogFile.debugLogging) Timber.tag("MarqueeIcons").d("${t.name} icon=${t.iconName} tint=#%08X".format(t.tint))
}


/**
 * The one way a Marquee list changes (AGENTS.md, "Smooth lists"): rows that stay keep their place (and the
 * remote's spot), only what was added or dropped moves, and a card is drawn again only when what it shows
 * changed. Filtering, "More" and new results never reload the page, jump the focus or redraw the rest.
 * [key] says which item is which. An item is redrawn when it is no longer equal (`==`) to what it was, so a
 * list's items are data classes holding everything their card shows; [unchanged] is for the rare item that
 * holds more than it shows. Set the adapter's new data first, then call this with the old and new lists.
 * Never tell the adapter that everything changed: that redraws every card (the Smooth lists check in CI fails it).
 */
fun <T> androidx.recyclerview.widget.RecyclerView.Adapter<*>.swapIn(old: List<T>, new: List<T>, key: (T) -> Any?, moves: Boolean = false, unchanged: (T, T) -> Boolean = { a, b -> a == b }) {
    val was = old.toList()
    val now = new.toList()
    androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
        override fun getOldListSize() = was.size
        override fun getNewListSize() = now.size
        override fun areItemsTheSame(a: Int, b: Int) = key(was[a]) == key(now[b])
        override fun areContentsTheSame(a: Int, b: Int) = unchanged(was[a], now[b])
    }, moves).dispatchUpdatesTo(this)
}

/** Debug builds: what each card holder last showed, so a redraw of the same thing is told apart (tools/screens/smooth.sh) */
object BoundCards { val last = java.util.WeakHashMap<androidx.recyclerview.widget.RecyclerView.ViewHolder, Any>() }

/**
 * Debug builds: a card's bind is the section "mq.bind", or "mq.bind.same" when the card already showed [now]
 * (a redraw that changed nothing: AGENTS.md, The main thread only draws). Release builds run [block] only.
 */
inline fun androidx.recyclerview.widget.RecyclerView.ViewHolder.bound(now: Any, block: () -> Unit) {
    if (!dev.icaruslab.marquee.BuildConfig.DEBUG) return block()
    val same = BoundCards.last.put(this, now) == now
    traced(if (same) "mq.bind.same" else "mq.bind", block)
}

/** Debug builds: a named section in the system trace (tools/screens/firstdown.sh reads them); release builds run [block] only */
inline fun <T> traced(name: String, block: () -> T): T {
    if (!dev.icaruslab.marquee.BuildConfig.DEBUG) return block()
    android.os.Trace.beginSection(name.take(120))
    val t = System.nanoTime()
    try { return block() } finally { android.os.Trace.endSection(); MainWatch.note(name.substringBefore(' '), System.nanoTime() - t) }
}

/**
 * Debug builds (tools/screens/firstdown.sh): for [watch] ms, every main-thread message that runs longer than 16 ms
 * is logged with what it was (the Handler and Runnable, a coroutine names its own class and line) and the
 * traced() sections that ran inside it.
 */
object MainWatch {
    private var until = 0L
    private var start = 0L
    private var what = ""
    private val inside = LinkedHashMap<String, LongArray>()
    fun note(name: String, ns: Long) {
        if (until == 0L || android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return
        inside.getOrPut(name) { LongArray(2) }.let { it[0] += ns; it[1]++ }
    }
    /** Each slow frame of [w] split into Android's own phases (FrameMetrics), so a slow frame says where its time went */
    fun frames(w: android.view.Window, ms: Long) {
        val stop = android.os.SystemClock.uptimeMillis() + ms
        val l = object : android.view.Window.OnFrameMetricsAvailableListener {
            // frames keep arriving until the removal runs on the main thread: remove once, or the second removal throws
            private val removing = java.util.concurrent.atomic.AtomicBoolean(false)
            override fun onFrameMetricsAvailable(win: android.view.Window, m: android.view.FrameMetrics, dropped: Int) {
                fun f(k: Int) = m.getMetric(k) / 1_000_000
                val total = f(android.view.FrameMetrics.TOTAL_DURATION)
                if (total > 50) Timber.tag("Marquee").i("frame $total ms at ${android.os.SystemClock.uptimeMillis()}: " +
                    "input ${f(android.view.FrameMetrics.INPUT_HANDLING_DURATION)}, animation ${f(android.view.FrameMetrics.ANIMATION_DURATION)}, " +
                    "measure+layout ${f(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION)}, draw ${f(android.view.FrameMetrics.DRAW_DURATION)}, " +
                    "sync ${f(android.view.FrameMetrics.SYNC_DURATION)}, GPU commands ${f(android.view.FrameMetrics.COMMAND_ISSUE_DURATION)}, " +
                    "swap ${f(android.view.FrameMetrics.SWAP_BUFFERS_DURATION)}, waited ${f(android.view.FrameMetrics.UNKNOWN_DELAY_DURATION)}")
                if (android.os.SystemClock.uptimeMillis() > stop && removing.compareAndSet(false, true)) android.os.Handler(android.os.Looper.getMainLooper()).post { win.removeOnFrameMetricsAvailableListener(this) }
            }
        }
        w.addOnFrameMetricsAvailableListener(l, android.os.Handler(android.os.HandlerThread("frames").apply { start() }.looper))
    }

    fun watch(ms: Long) {
        until = android.os.SystemClock.uptimeMillis() + ms
        android.os.Looper.getMainLooper().setMessageLogging { line ->
            val now = android.os.SystemClock.uptimeMillis()
            if (line.startsWith(">>>>>")) { start = now; what = line; inside.clear() }
            else if (line.startsWith("<<<<<")) {
                val took = now - start
                if (took > 16) Timber.tag("Marquee").i("main busy $took ms at $now: " +
                    what.substringAfter("} ").take(200) + " | " + inside.entries.joinToString(", ") { (k, v) -> "$k ${v[0] / 1_000_000} ms x${v[1]}" })
                if (now > until) { until = 0L; android.os.Looper.getMainLooper().setMessageLogging(null) }
            }
        }
    }
}

/**
 * A title too long for its card scrolls once while [on], then rests at its start; off, it ends
 * in "…". Android's own TextView marquee: a title that fits never moves.
 */
fun TextView.scrollOnce(on: Boolean) {
    // maxLines = 1 alone still wraps, so the marquee never starts and the second line is cut off.
    // setSingleLine(true) is API 1; it installs SingleLineTransformationMethod (API 1 getter), which tells
    // us it was done without the API 29+ isSingleLine getter that crashed older devices.
    if (transformationMethod !is android.text.method.SingleLineTransformationMethod) setSingleLine(true)
    marqueeRepeatLimit = 1
    val e = if (on) TextUtils.TruncateAt.MARQUEE else TextUtils.TruncateAt.END
    if (ellipsize != e) ellipsize = e
    if (isSelected != on) {
        isSelected = on
        // debug builds (tools/screens/titles.sh): where the title is and whether it fits, once it is laid out
        if (on && dev.icaruslab.marquee.BuildConfig.DEBUG) postDelayed({
            val at = IntArray(2).also { getLocationOnScreen(it) }
            val need = paint.measureText(text.toString()) + totalPaddingLeft + totalPaddingRight
            Timber.tag("Marquee").i("scroll title '$text' at ${at[0]},${at[1]},${at[0] + width},${at[1] + height} " +
                "fits=${need <= width}")
        }, 400)
    }
}
