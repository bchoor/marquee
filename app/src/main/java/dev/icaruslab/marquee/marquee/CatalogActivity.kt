package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "See all" at the end of an add-on catalog's row: the whole catalog as a grid of posters under the hero, read
 * page by page (the catalog's "skip" extra) until it ends or [MOST] titles are in. Back returns to the row.
 */
class CatalogActivity : PageActivity() {
    override val area = HomeActivity.HOME
    override val topLevel = false

    private lateinit var hero: dev.icaruslab.marquee.marquee.skin.HeroPart
    private val rows = RowsAdapter({ if (it.type != RowPlan.TYPE) hero.show(it) }, { Session.open(this, it) }, skinOf = { skin })
    private lateinit var list: RecyclerView
    private lateinit var status: TextView
    private lateinit var rowsArea: Zone
    private val items = mutableListOf<Item>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra(KEY).orEmpty()
        val title = intent.getStringExtra(TITLE).orEmpty()
        hero = skin.hero(this)
        list = rowsList(this, rows)
        status = statusLabel().apply { text = "Loading $title…" }
        val body = FrameLayout(this).apply {
            addView(list, match())
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Ui.EDGE - Ui.RAIL) })
        }
        setFrame(skin.browse(this, null, hero, body))
        rowsArea = rowsZone("rows", list)
        zones(rowsArea, rowsArea)

        lifecycleScope.launch {
            val addons = Session.addons.ifEmpty { Session.ensureAddons() }
            val c = HomeCatalogs.all(addons).firstOrNull { HomeCatalogs.key(it) == key }
            if (c == null) { status.text = "This catalog is no longer offered by your add-ons"; return@launch }
            // page after page, each shown as it lands; an add-on that ignores "skip" answers the same page again, which ends it
            while (items.size < MOST) {
                val extra = listOf(c.extra, if (items.isEmpty()) "" else "skip=${items.size}").filter { it.isNotEmpty() }.joinToString("&")
                val page = withTimeoutOrNull(20_000) {
                    try {
                        Api.read(c.addon.url("catalog", c.type, c.id, extra)) { j -> j.optJSONArray("metas").objects()
                            .map(Item::from).filter { it.id.isNotEmpty() && it.poster.isNotEmpty() }
                            .map { if (it.type.isEmpty()) it.copy(type = c.type) else it } }
                    } catch (err: Exception) { LogFile.failed("CatalogActivity.onCreate", err); null } // why: no answer leaves this part out; the screen shows what it has
                }.orEmpty()
                val seen = items.map { it.id }.toSet()
                val fresh = page.filter { it.id !in seen }
                if (fresh.isEmpty()) break
                val first = items.isEmpty()
                items += fresh
                show(title)
                if (first) { hero.show(items.first()); list.post { focus(rowsArea) } }
            }
            if (items.isEmpty()) status.text = "$title has nothing to show right now"
        }
    }

    /** The titles as lines of posters as wide as the page fits; only the first line has the heading, with the count */
    private fun show(title: String) {
        status.text = ""
        val widthDp = (if (list.width > 0) list.width / resources.displayMetrics.density else resources.configuration.screenWidthDp - Ui.RAIL.toFloat()).toInt()
        val cols = ((widthDp - 16 - 48 + 12) / 112).coerceAtLeast(1)
        val grid = items.chunked(cols).mapIndexed { i, line -> Row(if (i == 0) title else "$title ${i + 1}", line, kind = GRID, heading = i == 0, count = items.size) }
        val before = rows.rows.toList()
        rows.rows.clear()
        rows.rows.addAll(grid)
        rows.swapIn(before, grid, Row::title)
        if (LogFile.debugLogging) timber.log.Timber.tag("MarqueeHome").d("catalog page $title: ${items.size} titles")
    }

    companion object {
        /** The "See all" card's type */
        const val TYPE = "seeall"
        private const val KEY = "catalog_key"
        private const val TITLE = "catalog_title"
        private const val GRID = "catalog"
        /** The most titles read for one catalog */
        private const val MOST = 300

        /** The card that ends a catalog's row: OK opens the whole catalog */
        fun seeAll(c: Catalog, title: String) = Item("\u0000all|" + HomeCatalogs.key(c), TYPE, "See all", "", "", HomeCatalogs.key(c), "", subtitle = title)

        fun open(ctx: Context, card: Item) =
            ctx.startActivity(Intent(ctx, CatalogActivity::class.java).putExtra(KEY, card.description).putExtra(TITLE, card.subtitle))
    }
}
