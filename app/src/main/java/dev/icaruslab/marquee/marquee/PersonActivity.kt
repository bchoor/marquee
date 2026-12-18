package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import kotlinx.coroutines.launch

/**
 * A cast member's own page. Opened from a face in a title's cast
 * row; Back goes back to that title. Mock-up: cast-profile/sketch.md.
 *
 * The top stays put: their portrait, name, one line of facts, their story (5 lines, height kept) and one line naming
 * the card under the remote and their part in it. Under it, Home's rows: Starring, Supporting, Directed by,
 * Appearances, grouped as Search groups a person (Tmdb.profile). Everything is fetched off the main thread; the page
 * only puts the finished answer on screen.
 */
class PersonActivity : PageActivity() {
    override val area = HomeActivity.MOVIES
    override val topLevel = false

    private val rows = RowsAdapter({ focused(it) }, { Session.open(this, it) }, skinOf = { skin }, spotlight = true)
    private lateinit var list: RecyclerView
    private lateinit var backdrop: ImageView
    private lateinit var portrait: ImageView
    private lateinit var name: TextView
    private lateinit var facts: TextView
    private lateinit var bio: TextView
    private lateinit var focusLine: TextView
    private lateinit var status: TextView
    private var roles: Map<String, String> = emptyMap()
    private lateinit var rowsArea: Zone

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // debug builds: every main-thread message over 16 ms for the page's first 15 s (cast-profile.sh C8)
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) MainWatch.watch(15_000)
        val id = intent.getIntExtra(ID, 0)
        val known = intent.getStringExtra(NAME).orEmpty()
        // traced: MainWatch names the page's own work inside a slow launch message (cast-profile.sh C8)
        val (art, column) = traced("mq.person.views") { views(known) }
        traced("mq.person.frame") {
            setFrame(FrameLayout(this).apply {
                addView(art, FrameLayout.LayoutParams(dp(Ui.ART_W), dp(Ui.ART_H), Gravity.TOP or Gravity.END))
                addView(column, match())
            })
        }

        // one zone: the rows (the top has nothing to press); ◀ past a row's start opens the menu, Back leaves
        rowsArea = rowsZone("rows", list)
        zones(rowsArea, rowsArea)

        lifecycleScope.launch {
            val p = Tmdb.profile(id)
            if (isFinishing) return@launch
            if (p == null) { status.text = "Couldn't load ${known.ifEmpty { "this person" }}"; facts.background = null; bio.background = null; return@launch }
            show(p)
        }
    }

    /** The page's views (the art top right, and the column: the top over the rows), all empty until the answer lands */
    private fun views(known: String): Pair<View, View> {
        // the art of their best-known title, top right, fading into the page as the hero's does
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val art = FrameLayout(this).apply {
            addView(backdrop, match())
            addView(View(context).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.22f, 0.55f)) }, match())
            addView(View(context).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, Color.TRANSPARENT), floatArrayOf(0f, 0.45f)) }, match())
        }

        // the portrait: 2:3, a grey block of the same size until (or when there is no) photo
        portrait = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = round(Ui.SURFACE_2, 8, this@PersonActivity)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            contentDescription = "portrait"
            intent.getStringExtra(PHOTO)?.takeIf { it.isNotEmpty() }?.let { load(it) }
        }
        name = label(known, 28f, bold = true).apply { letterSpacing = 0.12f; isAllCaps = true }
        facts = label("", 12f, Ui.MUTED, lines = 1, reserve = true).apply { background = Skeleton(1, dp(12).toFloat(), dp(3).toFloat()) }
        bio = label("", 13f, lines = BIO_LINES, reserve = true).apply {
            setLineSpacing(0f, 1.15f)
            background = Skeleton(BIO_LINES, lineHeight.toFloat(), dp(3).toFloat())
        }
        focusLine = label("", 12f, Ui.MUTED, lines = 1, reserve = true)

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(facts, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            addView(bio, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            addView(focusLine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            addView(portrait, LinearLayout.LayoutParams(dp(PORTRAIT_W), dp(PORTRAIT_H)))
            addView(info, LinearLayout.LayoutParams(dp(INFO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(20) })
        }

        // Home's rows, under the top; what the page is doing shows where they start
        list = rowsList(this, rows)
        status = statusLabel().apply { text = "Loading ${known.ifEmpty { "their work" }}…" }
        val body = FrameLayout(this).apply {
            addView(list, match())
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Ui.EDGE - Ui.RAIL) })
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(HEAD_TOP); marginStart = dp(Ui.EDGE) })
            addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(Ui.ROWS_GAP); marginStart = dp(Ui.RAIL) })
        }
        return art to column
    }

    /** The finished answer on screen: the top's words, then the rows; the remote lands on the first card */
    private fun show(p: Tmdb.Profile) = traced("mq.person.show") {
        roles = p.roles
        timber.log.Timber.tag("Marquee").i("person \"${p.name}\": shown=${p.rows.map { "${it.title}:${it.items.size}" }}")
        if (p.name.isNotEmpty()) name.text = p.name
        if (p.photo.isNotEmpty()) portrait.load(p.photo)
        facts.background = null
        facts.text = factLine(p)
        bio.background = null
        bio.text = p.bio
        p.rows.firstNotNullOfOrNull { r -> r.items.firstOrNull { it.background.isNotEmpty() } }?.let { backdrop.load(it.background) }
        status.text = if (p.rows.isEmpty()) "No titles found for ${p.name}" else ""
        val before = rows.rows.toList()
        rows.rows.clear()
        rows.rows.addAll(p.rows)
        rows.swapIn(before, p.rows, Row::title)
        p.rows.firstOrNull()?.items?.firstOrNull()?.let { focused(it) }
        if (p.rows.isNotEmpty()) focus(rowsArea)
    }

    /** "Actor · Born 9 Jul 1956, Concord, California, USA · 70" */
    private fun factLine(p: Tmdb.Profile): String {
        val job = when (p.department) { "Acting" -> "Actor"; "Directing" -> "Director"; "Writing" -> "Writer"; "Production" -> "Producer"; else -> p.department }
        val born = date(p.born)
        val age = age(p.born, p.died)
        return listOf(job,
            born?.let { "Born $it" + (if (p.place.isNotEmpty()) ", ${p.place}" else "") }.orEmpty(),
            date(p.died)?.let { "Died $it" }.orEmpty(),
            age?.toString().orEmpty()).filter { it.isNotEmpty() }.joinToString("  ·  ")
    }

    private fun date(iso: String): String? = try {
        java.time.LocalDate.parse(iso).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.US))
    } catch (err: Exception) { LogFile.failed("PersonActivity.date", err); null } // why: an unreadable value reads as the default

    private fun age(born: String, died: String): Int? = try {
        val b = java.time.LocalDate.parse(born)
        val end = if (died.isNotEmpty()) java.time.LocalDate.parse(died) else java.time.LocalDate.now()
        java.time.Period.between(b, end).years
    } catch (err: Exception) { LogFile.failed("PersonActivity.age", err); null } // why: an unreadable value reads as the default

    /** The card under the remote, from memory only: its name, year, score and their part in it */
    private fun focused(item: Item) {
        current = item
        // the IMDb rating comes with the title's details: paint again when it lands, if the card still has the remote
        Session.caption(item) { if (current === item) paintFocused(item) }
        paintFocused(item)
    }

    private var current: Item? = null

    private fun paintFocused(item: Item) {
        val part = roles[item.id + item.videoId].orEmpty()
        focusLine.text = listOf("▸ " + item.name, item.subtitle, Session.yearOf(item), Session.ratingOf(item).takeIf { it.isNotEmpty() }?.let { "★ $it" }.orEmpty(), part)
            .filter { it.isNotEmpty() }.joinToString("  ·  ")
    }

    companion object {
        const val ID = "person_id"
        const val NAME = "person_name"
        const val PHOTO = "person_photo"
        private const val PORTRAIT_W = 120
        private const val PORTRAIT_H = 180
        private const val INFO_W = 560
        private const val HEAD_TOP = 24
        private const val BIO_LINES = 5

        /** A person's page; with no TMDB id there is nothing to show, so their name goes to Search as before */
        fun open(ctx: Context, p: Tmdb.Person) {
            if (p.id <= 0) {
                ctx.startActivity(Intent(ctx, SearchActivity::class.java).setAction(Intent.ACTION_SEARCH).putExtra(android.app.SearchManager.QUERY, p.name))
                return
            }
            ctx.startActivity(Intent(ctx, PersonActivity::class.java).putExtra(ID, p.id).putExtra(NAME, p.name).putExtra(PHOTO, p.photo))
        }
    }
}
