package com.notdxbi.dxbi.tv.marquee

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.launch

/**
 * One collection: a banner with how far you are ("3 of 6 watched", up next), then its films as
 * posters in release order. Watched ones are dimmed with a ✓, a half-watched one shows its line, and
 * the remote starts on Up next. OK opens the normal title page.
 */
class CollectionActivity : AppCompatActivity() {
    private lateinit var kicker: TextView
    private lateinit var count: TextView
    private lateinit var bar: View
    private lateinit var track: View
    private lateinit var upNext: TextView
    private lateinit var playNext: LinearLayout
    private lateinit var list: RecyclerView
    private lateinit var status: TextView
    private val adapter = FilmsAdapter { Session.open(this, it.item()) }
    private var films: List<Collections.Film> = emptyList()
    private var focused = false
    private val id by lazy { intent.getStringExtra("id").orEmpty() }
    private lateinit var pinButton: ImageView

    private fun self() = Item(id, Collections.TYPE, intent.getStringExtra("name").orEmpty(), intent.getStringExtra("poster").orEmpty(),
        intent.getStringExtra("background").orEmpty(), intent.getStringExtra("description").orEmpty(), "")

    private fun paintPin() {
        val on = Collections.isPinned(id)
        pinButton.setImageResource(if (on) R.drawable.ic_mq_check else R.drawable.ic_mq_add)
        pinButton.contentDescription = if (on) "Unpin collection" else "Pin collection"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG); clipChildren = false }
        val picture = FrameLayout(this)
        val backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        picture.addView(backdrop, match())
        picture.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BG, 0x000B1026)) },
            FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        picture.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, 0x000B1026)) },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(180), Gravity.BOTTOM))
        root.addView(picture, FrameLayout.LayoutParams(dp(680), dp(384), Gravity.TOP or Gravity.END))
        backdrop.load(intent.getStringExtra("background")?.ifEmpty { null })

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(48), dp(24), 0, dp(12)); clipChildren = false; clipToPadding = false }
        // Back, as on every other page
        content.addView(iconButton(R.drawable.ic_mq_back, "Back").apply { setOnClickListener { finish() } },
            LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(12) })
        kicker = label("COLLECTION", 12f, Ui.PEACH, bold = true).apply { letterSpacing = 0.12f }
        content.addView(kicker)
        content.addView(label(intent.getStringExtra("name").orEmpty(), 32f, bold = true, lines = 2), LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val progress = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        count = label("", 15f, bold = true)
        progress.addView(count, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(14) })
        val barBox = FrameLayout(this)
        track = View(this).apply { background = round(Ui.SURFACE_2, 3, context) }
        barBox.addView(track, FrameLayout.LayoutParams(dp(200), dp(6)))
        bar = View(this).apply { background = round(Ui.ACCENT, 3, context) }
        barBox.addView(bar, FrameLayout.LayoutParams(0, dp(6)))
        progress.addView(barBox)
        content.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        content.addView(label(intent.getStringExtra("description").orEmpty(), 14f, lines = 2).apply { setLineSpacing(0f, 1.15f) },
            LinearLayout.LayoutParams(dp(460), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        upNext = label("", 14f, Ui.MUTED)
        content.addView(upNext, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        playNext = pillButton(R.drawable.ic_mq_play, "Play", primary = true).apply {
            setOnClickListener { Collections.standing(films).next?.let { Session.open(this@CollectionActivity, it.item(), autoplay = true) } }
            visibility = View.INVISIBLE
        }
        // Play next, then Pin: pinned collections come first on the Collections page and in My List
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        actions.addView(playNext, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        pinButton = iconButton(R.drawable.ic_mq_add, "Pin collection").apply { setOnClickListener { Collections.togglePin(self()); paintPin() } }
        actions.addView(pinButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        paintPin()
        content.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        status = label("Loading the films…", 14f, Ui.MUTED)
        content.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(28) })
        list = scrollList(this).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            adapter = this@CollectionActivity.adapter
            itemAnimator = null
            clipToPadding = false
            clipChildren = true
            setPadding(dp(4), dp(10), dp(48), dp(10))
        }
        // the row takes the height left under the header, and its cards are sized to fit it whole
        content.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(content, match())
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            try { Play.library = Api.library().associateBy { it.optString("_id") }.toMutableMap() } catch (_: Exception) {}
            films = Collections.films(id)
            paint()
        }
    }

    private fun paint() {
        if (films.isEmpty()) { status.text = "Couldn't load this collection's films"; status.visibility = View.VISIBLE; return }
        status.visibility = View.GONE
        val s = Collections.standing(films)
        kicker.text = "COLLECTION  ·  ${s.total} FILMS  ·  ${Collections.years(films)}"
        count.text = if (s.watched >= s.total) "All ${s.total} watched" else "${s.watched} of ${s.total} watched"
        bar.layoutParams = (bar.layoutParams as FrameLayout.LayoutParams).apply { width = (dp(200) * s.watched / s.total.coerceAtLeast(1)) }
        bar.requestLayout()
        upNext.text = s.next?.let { "Up next: ${it.title} (${it.year})" }.orEmpty()
        playNext.visibility = if (s.next != null) View.VISIBLE else View.GONE
        adapter.next = s.next?.id
        val before = adapter.films
        adapter.films = films
        adapter.swapIn(before, films, { a, b -> a.id == b.id })
        if (!focused) {
            focused = true
            val at = films.indexOfFirst { it.id == s.next?.id }.coerceAtLeast(0)
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(at, dp(120))
            list.post { list.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() ?: list.getChildAt(0)?.requestFocus() }
        }
    }

    private class FilmsAdapter(private val onOpen: (Collections.Film) -> Unit) : RecyclerView.Adapter<FilmsAdapter.Holder>() {
        var films: List<Collections.Film> = emptyList()
        var next: String? = null

        class Holder(view: View, val card: FrameLayout, val image: ImageView, val shade: View, val check: TextView, val tag: TextView,
                     val line: View, val title: TextView, val info: TextView) : RecyclerView.ViewHolder(view)

        override fun getItemCount() = films.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            // poster as tall as the row allows, under 198dp, with room left for the title and year
            // lines and the focus grow: the words under a card are never cut by the screen's edge
            val room = parent.height - parent.paddingTop - parent.paddingBottom - ctx.dp(56)
            val h = if (room > 0) minOf(ctx.dp(198), room) else ctx.dp(198)
            val w = h * 2 / 3
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(16) }
            }
            val card = FrameLayout(ctx).apply {
                background = round(Ui.SURFACE_2, 8, ctx)
                foreground = icon(ctx, R.drawable.mq_focus)
                clipToOutline = true
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                isFocusable = true
                isClickable = true
            }
            val image = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            card.addView(image, match())
            val shade = View(ctx).apply { setBackgroundColor(0x990B1026.toInt()) }
            card.addView(shade, match())
            val check = ctx.label("✓", 14f, Ui.BG, bold = true).apply {
                gravity = Gravity.CENTER
                background = round(Ui.GO, 12, ctx)
            }
            card.addView(check, FrameLayout.LayoutParams(ctx.dp(24), ctx.dp(24), Gravity.TOP or Gravity.END).apply { setMargins(0, ctx.dp(8), ctx.dp(8), 0) })
            val tag = ctx.label("UP NEXT", 10f, Ui.BG, bold = true).apply {
                letterSpacing = 0.08f
                background = round(Ui.ACCENT, 4, ctx)
                setPadding(ctx.dp(6), ctx.dp(3), ctx.dp(6), ctx.dp(3))
            }
            card.addView(tag, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(ctx.dp(8), ctx.dp(8), 0, 0) })
            card.addView(View(ctx).apply { setBackgroundColor(0x40FFFFFF) }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, ctx.dp(3), Gravity.BOTTOM))
            val line = View(ctx).apply { setBackgroundColor(Ui.ACCENT) }
            card.addView(line, FrameLayout.LayoutParams(0, ctx.dp(3), Gravity.BOTTOM))
            box.addView(card, LinearLayout.LayoutParams(w, h))
            val title = ctx.label("", 13f, bold = true)
            box.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8) })
            val info = ctx.label("", 11f, Ui.MUTED)
            box.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(3) })
            return Holder(box, card, image, shade, check, tag, line, title, info)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val f = films[position]
            val watched = Collections.watched(f.id)
            val part = Collections.progress(f.id)
            h.image.load("https://images.metahub.space/poster/medium/${f.id}/img")
            h.shade.visibility = if (watched) View.VISIBLE else View.GONE
            h.check.visibility = if (watched) View.VISIBLE else View.GONE
            h.tag.visibility = if (f.id == next) View.VISIBLE else View.GONE
            h.line.layoutParams = (h.line.layoutParams as FrameLayout.LayoutParams).apply { width = (h.card.width.takeIf { it > 0 } ?: h.card.layoutParams.width).let { (it * part).toInt() } }
            h.title.text = f.title
            h.title.setTextColor(if (watched) Ui.MUTED else Ui.TEXT)
            h.info.text = listOf(f.year, f.rating.takeIf { it.isNotEmpty() }?.let { "IMDb $it" }.orEmpty()).filter { it.isNotEmpty() }.joinToString("  ·  ")
            h.card.contentDescription = f.title + if (watched) ", watched" else ""
            h.card.setOnClickListener { onOpen(f) }
            h.card.setOnFocusChangeListener { v, has ->
                v.animate().scaleX(if (has) 1.08f else 1f).scaleY(if (has) 1.08f else 1f).setDuration(120).start()
                v.elevation = if (has) v.dp(6).toFloat() else 0f
            }
        }
    }

    companion object {
        fun open(activity: android.app.Activity, item: Item) {
            activity.startActivity(Intent(activity, CollectionActivity::class.java)
                .putExtra("id", item.id).putExtra("name", item.name)
                .putExtra("background", item.background.ifEmpty { item.poster }).putExtra("description", item.description)
                .putExtra("poster", item.poster))
        }
    }
}
