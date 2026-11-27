package com.notdxbi.dxbi.tv.marquee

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
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.launch

/**
 * Hold OK on any poster, anywhere in the app: one small menu beside it, with what fits the title
 * (Play or Resume, Trailer, My List, More like this). Back closes it. ▶ on a poster plays at once.
 */
object QuickMenu {
    /** A screen that shows My List (Home) hears when the menu changed it */
    interface Listener { fun listChanged() }

    /** ▶ on a poster: plays straight away (a collection opens its page) */
    fun play(activity: Activity, item: Item) = Session.open(activity, item, autoplay = item.type != Collections.TYPE)

    /** One menu item: its icon, its name, what OK on it does */
    class Entry(val icon: Int, val name: String, val action: () -> Unit)

    fun show(activity: Activity, anchor: View, item: Item) {
        val list = mutableListOf<Entry>()
        val collection = item.type == Collections.TYPE
        if (collection) list += Entry(R.drawable.ic_mq_play, "Open collection") { Session.open(activity, item) }
        else list += Entry(R.drawable.ic_mq_play, Session.playWord(item)) { play(activity, item) }
        if (!collection) list += Entry(R.drawable.ic_mq_trailer, "Trailer") { trailer(activity, item) }
        val on = if (collection) Collections.isPinned(item.id) else Play.inWatchlist(item.id)
        list += Entry(if (on) R.drawable.ic_mq_check else R.drawable.ic_mq_add, if (on) "Remove from My List" else "Add to My List") { toggleList(activity, item, on) }
        if (!collection && Tmdb.enabled && item.id.startsWith("tt")) list += Entry(R.drawable.ic_mq_discover, "More like this") {
            activity.startActivity(Intent(activity, DiscoverActivity::class.java)
                .putExtra("like_imdb", item.id.substringBefore(':')).putExtra("like_type", item.type).putExtra("like_name", item.name))
        }
        list += Entry(R.drawable.ic_mq_info, if (item.type == "series") "Show page" else if (collection) "Collection page" else "Movie page") { Session.open(activity, item) }
        menu(activity, anchor, list)
    }

    /** The menu itself, beside [anchor]: any screen can fill it with its own entries (an episode's) */
    fun menu(activity: Activity, anchor: View, entries: List<Entry>) {
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Ui.SHEET_PANEL, 10, activity, 1, 0x33FFFFFF)
            setPadding(activity.dp(6), activity.dp(6), activity.dp(6), activity.dp(6))
            elevation = activity.dp(16).toFloat()
        }
        val popup = PopupWindow(panel, activity.dp(230), LinearLayout.LayoutParams.WRAP_CONTENT, true)
        fun add(icon: Int, name: String, action: () -> Unit) {
            panel.addView(row(activity, icon, name).apply { setOnClickListener { popup.dismiss(); action() } },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = activity.dp(2) })
        }
        for (e in entries) add(e.icon, e.name, e.action)

        // beside the poster: to its right when there's room, else to its left
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val at = IntArray(2).also { anchor.getLocationOnScreen(it) }
        val screen = activity.resources.displayMetrics
        val w = activity.dp(230)
        val x = if (at[0] + anchor.width + activity.dp(10) + w < screen.widthPixels) at[0] + anchor.width + activity.dp(10) else (at[0] - w - activity.dp(10)).coerceAtLeast(activity.dp(8))
        val y = at[1].coerceIn(activity.dp(8), (screen.heightPixels - panel.measuredHeight - activity.dp(8)).coerceAtLeast(activity.dp(8)))
        popup.showAtLocation(anchor.rootView, Gravity.TOP or Gravity.START, x, y)
        panel.getChildAt(0)?.requestFocus()
    }

    private fun row(activity: Activity, icon: Int, name: String) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        setPadding(activity.dp(12), activity.dp(9), activity.dp(12), activity.dp(9))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, 7, activity))
            addState(intArrayOf(), round(0x00000000, 7, activity))
        }
        val fg = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, Color.WHITE))
        addView(ImageView(activity).apply { setImageResource(icon); imageTintList = fg; isDuplicateParentStateEnabled = true },
            LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply { marginEnd = activity.dp(12) })
        addView(activity.label(name, 14f, bold = true).apply { setTextColor(fg); isDuplicateParentStateEnabled = true })
    }

    private fun trailer(activity: Activity, item: Item) {
        val owner = activity as? LifecycleOwner ?: return
        owner.lifecycleScope.launch {
            val yt = Session.trailerId(Session.meta(item.type, item.id))
            if (yt == null) Toast.makeText(activity, "No trailer for ${item.name}", Toast.LENGTH_SHORT).show()
            else Play.trailer(activity, yt, item.name)
        }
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
