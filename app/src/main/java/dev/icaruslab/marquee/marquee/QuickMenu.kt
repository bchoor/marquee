package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.icaruslab.marquee.R
import kotlinx.coroutines.launch

/**
 * Hold OK on any poster, anywhere in the app: one small menu beside it, with what fits the title
 * (Play or Resume, Trailer, My List, thumbs up and down, More like this). Back closes it. ▶ on a poster plays at once.
 */
object QuickMenu {
    /** A screen that shows My List (Home) hears when the menu changed it */
    interface Listener { fun listChanged() }

    /** ▶ on a poster: plays straight away (a collection opens its page) */
    fun play(activity: Activity, item: Item) = Session.open(activity, item, autoplay = item.type != Collections.TYPE)

    /** One menu item: its icon, its name, what OK on it does */
    class Entry(val icon: Int, val name: String, val tint: Int? = null, val action: () -> Unit) {
        /** A toggle (My List, Watched): its state's icon and colour (Icons.Toggle) */
        constructor(t: Icons.Toggle, name: String, action: () -> Unit) : this(t.icon, name, t.tint, action)
    }

    /** A poster's menu (mock s-quick): Play, Trailer, My List, More like this. A collection's: Play next film, My List, More like this */
    fun show(activity: Activity, anchor: View, item: Item) {
        val list = mutableListOf<Entry>()
        // a live or upcoming game: Play and Follow (kept apart from My List)
        if (Sports.isGame(item)) {
            list += Session.playWord(item).let { w -> Entry(Icons.play(w.startsWith("Resume")), w) { if (Sports.isLiveGame(item)) SportsLive.open(activity, item.id) else play(activity, item) } }
            val on = Sports.following(item.id)
            list += Entry(if (on) R.drawable.ic_mq_bookmark_added else R.drawable.ic_mq_bookmark, if (on) "Unfollow" else "Follow game") {
                Sports.setFollowing(item.id, !on)
                if (dev.icaruslab.marquee.BuildConfig.DEBUG) android.util.Log.i("MarqueeSports", "follow ${item.name}: ${!on}")
                (activity as? Listener)?.listChanged()
            }
            menu(activity, anchor, list)
            return
        }
        val collection = item.type == Collections.TYPE
        list += if (collection) Entry(R.drawable.ic_mq_play, "Play next film") { Session.open(activity, item, autoplay = true) }
            else Session.playWord(item).let { w -> Entry(Icons.play(w.startsWith("Resume")), w) { play(activity, item) } }
        if (!collection) list += Entry(R.drawable.ic_mq_trailer, "Trailer") { trailer(activity, item) }
        val on = if (collection) Collections.isPinned(item.id) else Play.inWatchlist(item.id)
        list += Entry(Icons.myList(on), Icons.myList(on).name) { toggleList(activity, item, on) }
        if (!collection && item.id.startsWith("tt")) {
            // one rating, two short rows: the lit one clears it, the other switches to it
            val t = Trakt.thumb(item.id)
            list += Entry(if (t == "up") R.drawable.ic_mq_thumb_up_on else R.drawable.ic_mq_thumb_up, if (t == "up") "Liked" else "Like") { Trakt.setThumb(item, if (t == "up") "" else "up"); (activity as? Listener)?.listChanged() }
            list += Entry(if (t == "down") R.drawable.ic_mq_thumb_down_on else R.drawable.ic_mq_thumb_down, if (t == "down") "Disliked" else "Dislike") { Trakt.setThumb(item, if (t == "down") "" else "down"); (activity as? Listener)?.listChanged() }
        }
        if (item.type == "movie" && item.id.startsWith("tt")) {
            // the eye follows the press: the state is kept at once, the answer only says whether it reached the account
            val seen = setOf(item.id.substringBefore(':'))
            if (Collections.watched(item.id)) list += Entry(Icons.watched(true), "Mark unwatched") { Play.markUnwatched(item) { ok -> progressChanged(activity, ok); Trakt.thumbsChanged(seen) }; Trakt.thumbsChanged(seen) }
            else list += Entry(Icons.watched(false), "Mark watched") { Play.markWatched(item) { ok -> progressChanged(activity, ok); Trakt.thumbsChanged(seen) }; Trakt.thumbsChanged(seen) }
        }
        if (Tmdb.enabled && (collection || item.id.startsWith("tt"))) list += Entry(R.drawable.ic_mq_discover, "More like this") { moreLike(activity, item) }
        val kept = Play.inProgress(item.id)
        if (!collection && (kept || WatchState.pausedOnTrakt(item.id))) {
            list += Entry(R.drawable.ic_mq_close, "Remove from Continue") { Play.dropProgress(item) { ok -> progressChanged(activity, ok) } }
        }
        menu(activity, anchor, list)
    }

    /** The menu itself, beside [anchor]: any screen can fill it with its own entries (an episode's) */
    fun menu(activity: Activity, anchor: View, entries: List<Entry>) {
        val w = activity.dp(WIDTH)
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Ui.SURFACE, 8, activity, 1, Ui.QUICK_LINE)
            setPadding(activity.dp(6), activity.dp(6), activity.dp(6), activity.dp(6))
            elevation = activity.dp(14).toFloat()
        }
        // a menu taller than the screen scrolls with the remote (Ui's vScroll follows focus), never runs off the edge
        val scroll = vScroll(activity, panel)
        val popup = PopupWindow(scroll, w, LinearLayout.LayoutParams.WRAP_CONTENT, true)
        entries.forEachIndexed { i, e -> panel.addView(row(activity, e.icon, e.name, e.tint).apply {
            setOnClickListener { popup.dismiss(); e.action() }
            if (dev.icaruslab.marquee.BuildConfig.DEBUG) setOnFocusChangeListener { v, has -> if (has) paneSeen("quick", v, i, entries.size) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }

        // beside what has focus: to its right when there's room, else to its left
        panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val at = IntArray(2).also { anchor.getLocationOnScreen(it) }
        val screen = activity.resources.displayMetrics
        val gap = activity.dp(10)
        val tall = minOf(panel.measuredHeight, screen.heightPixels - 2 * activity.dp(8))
        popup.height = tall
        val x = if (at[0] + anchor.width + gap + w < screen.widthPixels) at[0] + anchor.width + gap else (at[0] - w - gap).coerceAtLeast(activity.dp(8))
        val y = at[1].coerceIn(activity.dp(8), (screen.heightPixels - tall - activity.dp(8)).coerceAtLeast(activity.dp(8)))
        popup.showAtLocation(anchor.rootView, Gravity.TOP or Gravity.START, x, y)
        panel.getChildAt(0)?.requestFocus()
    }

    /** The menu's width, in dp (fits "Remove from Continue") */
    const val WIDTH = 220

    private fun row(activity: Activity, icon: Int, name: String, tint: Int? = null) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, 5, activity))
            addState(intArrayOf(), round(Color.TRANSPARENT, 5, activity))
        }
        val fg = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, Ui.TEXT))
        val iconFg = if (tint == null) fg else android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, tint))
        addView(ImageView(activity).apply { setImageResource(icon); imageTintList = iconFg; isDuplicateParentStateEnabled = true },
            LinearLayout.LayoutParams(activity.dp(16), activity.dp(16)).apply { marginEnd = activity.dp(9) })
        addView(activity.label(name, 14f).apply {
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(fg); isDuplicateParentStateEnabled = true
        })
    }

    /** Discover's "Like these", seeded with the title (a collection: its first film) */
    fun moreLike(activity: Activity, item: Item) {
        fun open(imdb: String, type: String) = activity.startActivity(Intent(activity, DiscoverActivity::class.java)
            .putExtra("like_imdb", imdb.substringBefore(':')).putExtra("like_type", type).putExtra("like_name", item.name))
        if (item.type != Collections.TYPE) { open(item.id, item.type); return }
        val owner = activity as? LifecycleOwner ?: return
        owner.lifecycleScope.launch {
            val first = try { Collections.films(item.id).firstOrNull() } catch (err: Exception) { LogFile.failed("QuickMenu.open", err); null } // why: no answer leaves this part out; the screen shows what it has
            if (first == null) Toast.makeText(activity, "Couldn't load ${item.name}", Toast.LENGTH_SHORT).show() else open(first.id, "movie")
        }
    }

    private fun trailer(activity: Activity, item: Item) {
        val owner = activity as? LifecycleOwner ?: return
        owner.lifecycleScope.launch {
            // TMDB's official trailer first, else the add-on's
            val yt = Tmdb.trailer(item.id.substringBefore(':'), item.type).ifEmpty { null } ?: Session.trailerId(Session.meta(item.type, item.id))
            if (yt == null) Toast.makeText(activity, "No trailer for ${item.name}", Toast.LENGTH_SHORT).show()
            else Play.trailer(activity, yt, item.name)
        }
    }

    private fun progressChanged(activity: Activity, ok: Boolean) {
        if (!ok) Toast.makeText(activity, "Couldn't update Continue watching", Toast.LENGTH_SHORT).show()
        (activity as? Listener)?.listChanged()
    }

    private fun toggleList(activity: Activity, item: Item, on: Boolean) {
        if (item.type == Collections.TYPE) {
            Collections.togglePin(item)
            (activity as? Listener)?.listChanged()
            return
        }
        Play.setWatchlist(item, !on) { ok ->
            if (!ok) Toast.makeText(activity, "Couldn't update My List", Toast.LENGTH_SHORT).show()
            else (activity as? Listener)?.listChanged()
        }
    }
}
