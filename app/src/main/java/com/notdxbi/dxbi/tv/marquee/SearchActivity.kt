package com.notdxbi.dxbi.tv.marquee

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.KeyEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder

/**
 * Search, as in the UI system (Bikram, 2026-11-27): the browse frame. The page line holds the search
 * field (the mic inside it), "6 results", and the recent searches; under it the hero and the result
 * rows with full-size posters. Every add-on that can search is asked as you type.
 * Opened with [PICK] (Discover's + Add a title), OK on a poster brings that title back instead.
 */
class SearchActivity : PageActivity() {
    override val area = "search"
    private val pick by lazy { intent.getBooleanExtra(PICK, false) }
    override val topLevel get() = !pick

    private val rows = RowsAdapter({ hero.show(it) }, { opened(it) })
    private lateinit var hero: Hero
    private lateinit var box: EditText
    private lateinit var mic: ImageView
    private lateinit var count: TextView
    private lateinit var recentWord: TextView
    private val recents = mutableListOf<TextView>()
    private lateinit var line: PageLine
    private lateinit var list: RecyclerView
    private var job: Job? = null
    private val collectionsFirst by lazy { intent.getBooleanExtra("collections", false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // ▼ in the field goes to the results even while the on-screen keyboard is up: the field sees the key
        // before the keyboard does. Back right after the keyboard closed itself only closes the keyboard,
        // never opens the side menu (Bikram, 2026-11-28: ▼ from the search box went down the menu).
        box = object : EditText(this) {
            override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) autoHidAt = 0L
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && rows.rows.isNotEmpty()) {
                    hideKeyboard(); goToResults(); return true
                }
                if (keyCode == KeyEvent.KEYCODE_BACK && android.os.SystemClock.uptimeMillis() - autoHidAt < 8_000) {
                    if (event.action == KeyEvent.ACTION_UP) autoHidAt = 0L
                    return true
                }
                return super.onKeyPreIme(keyCode, event)
            }
        }.apply {
            hint = when {
                pick -> "A movie or show you liked"
                collectionsFirst -> "Search collections, movies and shows"
                else -> "Search movies, shows, actors and collections"
            }
            setHintTextColor(Ui.MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = null
            setPadding(0, 0, 0, 0)
            includeFontPadding = false
        }
        // say it instead of typing it: the TV's own voice search, inside the field (▶ from the text)
        mic = ImageView(this).apply {
            setImageResource(R.drawable.ic_mq_mic)
            imageTintList = ColorStateList.valueOf(Ui.TEXT)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(Ui.FILL_FOCUSED, 12, this@SearchActivity, 2, Color.WHITE))
                addState(intArrayOf(), round(Color.TRANSPARENT, 12, this@SearchActivity))
            }
            contentDescription = "Voice search"
            isFocusable = true
            isClickable = true
            setOnClickListener { listen() }
        }
        val field = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(8), dp(7))
            // the field shows the white ring while its text is on the remote
            setAddStatesFromChildren(true)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(Ui.SURFACE_2, 6, this@SearchActivity, 2, Color.WHITE))
                addState(intArrayOf(), round(Ui.SURFACE_2, 6, this@SearchActivity))
            }
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_mq_search); imageTintList = ColorStateList.valueOf(Ui.MUTED) }, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(9); marginEnd = dp(8) })
            addView(mic, LinearLayout.LayoutParams(dp(22), dp(22)))
        }
        count = label("", 11f, Ui.MUTED)
        recentWord = label("Recent", 11f, Ui.MUTED)
        line = PageLine(this).add(field, width = dp(380)).add(count, push = true).add(recentWord)
        hero = Hero(this)
        // the same rows as Home: same posters, same docking, same room under the last row
        list = rowsList(this, rows)
        setFrame(browseLayout(line, hero, list))
        // the zones (nav-spec.md): the search line over the result rows
        val lineZone = zone("line", line.view) { entry = { box } }
        val results = rowsZone("results", list)
        stack(lineZone, results)
        zones(lineZone, lineZone, results)

        // the last search is still there when you come back to Search (Bikram, 2026-11-28)
        val kept = if (pick) null else last
        // after the app was closed, the last search is asked again at once
        val again = if (pick || kept != null) null else prefs.getString("last_search", null)?.takeIf { it.length >= 2 }
        if (kept != null) {
            box.setText(kept.query)
            box.setSelection(kept.query.length)
            rows.rows.addAll(kept.rows)
            rows.notifyDataSetChanged()
            count.text = kept.count
        }

        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                job?.cancel()
                val q = s?.toString().orEmpty()
                autoHidAt = 0L
                // a new query: the old results go at once, so nothing stale is ever on screen (Bikram, 2026-11-28)
                if (q.trim() != shownQuery) clearResults(if (q.trim().length >= 2) "Searching…" else "")
                job = lifecycleScope.launch { delay(600); search(q); hideKeyboardSoon() }
            }
        })
        box.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            job?.cancel()
            remember(box.text.toString())
            job = lifecycleScope.launch { search(box.text.toString()); goToResults() }
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)
            true
        }
        kept?.rows?.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
        showRecent()
        box.requestFocus()
        if (again != null) {
            box.setText(again)
            box.setSelection(again.length)
            job?.cancel()
            job = lifecycleScope.launch { search(again) }
        }
    }

    /** The query whose results are on screen */
    private var shownQuery = ""

    private fun clearResults(status: String) {
        shownQuery = ""
        val before = rows.rows.toList()
        rows.rows.clear()
        rows.swapIn(before, emptyList<Row>(), { a, b -> a.title == b.title }, { a, b -> a.items.map { it.id } == b.items.map { it.id } })
        hero.clear()
        count.text = status
    }

    /**
     * Results are in and typing has stopped: the keyboard (on screen, or the "use your phone" bar)
     * goes away, so ▼ on the remote moves from the field straight into the results.
     */
    private suspend fun hideKeyboardSoon() {
        delay(1_500)
        if (rows.rows.isEmpty() || !box.hasFocus()) return
        if ((getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0))
            autoHidAt = android.os.SystemClock.uptimeMillis()
    }

    /** When the keyboard last closed by itself: a Back soon after was meant for the keyboard */
    private var autoHidAt = 0L

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)
    }

    /** OK on a result: open it, or (picking for Discover) bring it back */
    private fun opened(item: Item) {
        remember(box.text.toString())
        if (!pick) { Session.open(this, item); return }
        setResult(RESULT_OK, Intent().putExtra(PICKED_ID, item.id).putExtra(PICKED_TYPE, item.type).putExtra(PICKED_NAME, item.name))
        finish()
    }

    // ---- Voice ----
    private val voice = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (said.isEmpty()) return@registerForActivityResult
        box.setText(said)
        box.setSelection(said.length)
        remember(said)
        job?.cancel()
        job = lifecycleScope.launch { search(said); goToResults() }
    }

    private fun listen() {
        val ask = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a movie, show or actor")
        // Google TV voice search first, so the TV never asks "Just once / Always"
        // between it and the text-to-speech app's recognizer.
        try { voice.launch(Intent(ask).setPackage("com.google.android.katniss")); return }
        catch (_: android.content.ActivityNotFoundException) {}
        try { voice.launch(ask) }
        catch (_: android.content.ActivityNotFoundException) { count.text = "This TV has no voice search" }
    }

    // ---- Recent searches, kept on this TV only: the last three on the page line ----
    private val prefs get() = getSharedPreferences("marquee", MODE_PRIVATE)

    private fun history(): List<String> =
        prefs.getString("searches", "").orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    private fun saveHistory(list: List<String>) = prefs.edit().putString("searches", list.take(12).joinToString("\n")).apply()

    private fun remember(text: String) {
        val q = text.trim()
        if (q.length < 2) return
        saveHistory(listOf(q) + history().filterNot { it.equals(q, ignoreCase = true) })
        showRecent()
    }

    private fun showRecent() {
        for (r in recents) line.view.removeView(r)
        recents.clear()
        val past = history().take(RECENT_SHOWN)
        recentWord.visibility = if (past.isEmpty()) View.GONE else View.VISIBLE
        for (q in past) {
            val chip = pill(listOf(q), sizeSp = 11f).apply {
                setPadding(dp(9), dp(3), dp(9), dp(3))
                setOnClickListener { box.setText(q); box.setSelection(q.length); remember(q); job?.cancel(); job = lifecycleScope.launch { search(q); goToResults() } }
                // Hold OK forgets it
                setOnLongClickListener { saveHistory(history().filterNot { it == q }); showRecent(); recents.firstOrNull()?.requestFocus() ?: box.requestFocus(); true }
            }
            recents += chip
            line.add(chip)
        }
    }

    private suspend fun search(text: String) {
        val q = text.trim()
        // the old answer is gone already (afterTextChanged); the new one comes in row by row, best first
        val fresh = mutableListOf<Row>()
        fun show(@Suppress("UNUSED_PARAMETER") done: Boolean) {
            val next = ranked(fresh, q)
            val before = rows.rows.toList()
            rows.rows.clear()
            rows.rows.addAll(next)
            rows.swapIn(before, next, { a, b -> a.title == b.title }, { a, b -> a.items.map { it.id } == b.items.map { it.id } })
            // until the remote reaches a result, the hero shows the first one
            if (list.focusedChild == null) next.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
        }
        shownQuery = q
        if (q.length < 2) { count.text = ""; show(true); if (!pick) { last = null; prefs.edit().remove("last_search").apply() }; return }
        val catalogs = Session.ensureAddons().flatMap { it.searchCatalogs() }
        count.text = "Searching…"
        val extra = "search=" + URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val coroutineScope = lifecycleScope
        // movie collections too ("thor" finds the Thor Collection); first when you came from Collections
        val collections = coroutineScope.async { if (pick) emptyList() else withTimeoutOrNull(15_000) { Collections.search(q) }.orEmpty() }
        // people too ("vidya balan" finds her work): Starring, Supporting, Directed by, Appearances
        val people = coroutineScope.async { if (pick) null else withTimeoutOrNull(20_000) { Tmdb.people(q) } }
        var found = 0
        fun addCollections(items: List<Item>) {
            if (items.isEmpty()) return
            fresh.add(Row("Collections", items, wide = true, kind = "collections"))
            show(false)
            found += items.size
        }
        val asked = catalogs.map { c ->
            c to coroutineScope.async {
                withTimeoutOrNull(15_000) {
                    try {
                        Api.get(c.addon.url("catalog", c.type, c.id, extra)).optJSONArray("metas").objects()
                            .map(Item::from).filter { it.id.isNotEmpty() }
                            .map { if (it.type.isEmpty()) it.copy(type = c.type) else it }
                    } catch (_: Exception) { null }
                }
            }
        }
        for ((c, answer) in asked) {
            val items = answer.await()?.let { fillCaptions(it) }?.let { exactFirst(it, q) } ?: continue
            if (items.isEmpty()) continue
            // one row per kind: a second add-on's answers join the first one's row
            val title = typeName(c.type)
            val at = fresh.indexOfFirst { it.title == title }
            if (at >= 0) {
                val merged = (fresh[at].items + items).distinctBy { it.id }
                found += merged.size - fresh[at].items.size
                fresh[at] = Row(title, merged)
            } else {
                fresh.add(Row(title, items))
                found += items.size
            }
            show(false)
        }
        addCollections(collections.await())
        val who = people.await()
        val rows = who?.rows.orEmpty()
        // a person's name with no title of that exact name: their work comes first and the add-ons'
        // word matches ("Where Is Vidya Balan?") go in one row under it; else people rows follow as before
        val titled = fresh.filter { it.kind != "collections" }
        val exact = titled.any { r -> r.items.any { norm(it.name) == norm(q) } }
        if (who != null && who.strong && !exact && rows.isNotEmpty()) {
            val matches = titled.flatMap { it.items }.distinctBy { it.id }
            // the person's rows, then the word matches, then any collections
            val others = fresh.filter { it.kind == "collections" }
            fresh.clear()
            fresh.addAll(rows)
            if (matches.isNotEmpty()) fresh.add(Row("Titles matching “$q”", matches))
            fresh.addAll(others)
            found = fresh.sumOf { it.items.size }
        } else if (!exact) {
            // a loose name match ("300" finds André 3000) only when no title is called what you typed
            for (r in rows) { fresh.add(r); found += r.items.size }
        }
        show(true)
        count.text = if (found == 0) "Nothing found for “$q”" else "$found ${if (found == 1) "result" else "results"}"
        if (!pick) { last = Kept(q, fresh.toList(), count.text.toString()); prefs.edit().putString("last_search", q).apply() }
    }

    /**
     * Row order: the row holding the title you typed exactly first (the film "300"), then Movies,
     * Shows and other titles, then Collections, then a person's rows. Collections never lead.
     */
    private fun ranked(rows: List<Row>, q: String): List<Row> {
        val n = norm(q)
        fun exact(r: Row) = r.kind != "collections" && r.items.any { norm(it.name) == n || norm("${it.name} ${it.year}") == n }
        val person = rows.filter { it.title.contains(" · ") }
        if (person.isNotEmpty() && rows.indexOf(person.first()) == 0) return rows // strong person search: their work leads, as built
        return rows.sortedBy { r ->
            when {
                exact(r) -> 0
                r.kind == "collections" -> 3
                r in person -> 4
                r.title == "Movies" -> 1
                else -> 2
            }
        }
    }

    /** The title you typed exactly ("venom the last dance" = "Venom: The Last Dance") comes first; the rest keep the add-on's order */
    private fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    private fun exactFirst(items: List<Item>, q: String): List<Item> {
        val n = norm(q)
        return items.sortedBy { when (norm(it.name)) { n -> 0; else -> if (norm("${it.name} ${it.year}") == n) 0 else 1 } }
    }

    /** Search answers often leave out the year and IMDb rating shown under each poster: read them from the title's details */
    private suspend fun fillCaptions(items: List<Item>): List<Item> {
        val scope = lifecycleScope
        return items.mapIndexed { i, it ->
            if ((it.year.isNotEmpty() && it.rating.isNotEmpty()) || i >= 30) scope.async { it }
            else scope.async {
                val m = withTimeoutOrNull(5_000) { Session.meta(it.type, it.id) } ?: return@async it
                val full = Item.from(m)
                it.copy(year = it.year.ifEmpty { full.year }, rating = it.rating.ifEmpty { full.rating })
            }
        }.map { it.await() }
    }

    private fun goToResults() {
        if (rows.rows.isEmpty()) return
        // the list may sit scrolled away from its first row (kept results): bring it back, then focus its first card
        list.scrollToPosition(0)
        fun land(): Boolean {
            val boxRow = list.layoutManager?.findViewByPosition(0) as? ViewGroup ?: return false
            val inner = (0 until boxRow.childCount).map { boxRow.getChildAt(it) }.firstOrNull { it is RecyclerView } as? RecyclerView
            return inner?.getChildAt(0)?.requestFocus() == true
        }
        // the rows lay out a frame or two later; try again until the first card takes focus
        for (wait in longArrayOf(60, 200, 450, 800)) list.postDelayed({ if (box.hasFocus() || mic.hasFocus()) land() }, wait)
    }

    // ▼ from the search line (the box or the mic) always goes into the results, whatever the keyboard did
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && rows.rows.isNotEmpty() && (box.hasFocus() || mic.hasFocus())) {
            if (event.action == KeyEvent.ACTION_DOWN) { hideKeyboard(); goToResults() }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }

    companion object {
        /** Discover's + Add a title: OK on a poster returns it */
        const val PICK = "pick"
        const val PICKED_ID = "picked_id"
        const val PICKED_TYPE = "picked_type"
        const val PICKED_NAME = "picked_name"
        private const val RECENT_SHOWN = 3

        /** The last search and its rows, while the app runs: Search opens showing them */
        private class Kept(val query: String, val rows: List<Row>, val count: String)
        private var last: Kept? = null
    }
}
