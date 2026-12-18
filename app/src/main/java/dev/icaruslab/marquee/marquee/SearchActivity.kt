package dev.icaruslab.marquee.marquee

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import dev.icaruslab.marquee.marquee.skin.skinTab
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import timber.log.Timber

/**
 * Search, as in the UI system: the browse frame. The page line holds the search
 * field (Android's SearchView; the keyboard has its own mic key), "6 results", and the recent searches; under it the hero and the result
 * rows with full-size posters. Every add-on that can search is asked as you type.
 * Opened with [PICK] (Discover's + Add a title), OK on a poster brings that title back instead.
 *
 * A skin whose [dev.icaruslab.marquee.marquee.skin.SearchLook.matinee] is on (Modern) draws its own page from the same
 * data: the app's letter keyboard and suggestions down the left while you type (the rows beside them), tabs on the page
 * line (All, Movies, Shows, Collections with their counts), and the results searched as you type.
 */
class SearchActivity : PageActivity() {
    override val area = "search"
    /** The Modern page (SearchLook.matinee) */
    private val matinee by lazy { skin.search.matinee }
    private val pick by lazy { intent.getBooleanExtra(PICK, false) }
    override val topLevel get() = !pick

    private val rows = RowsAdapter({ hero.show(it) }, { opened(it) }, skinOf = { skin }, spotlight = true)
    private lateinit var hero: dev.icaruslab.marquee.marquee.skin.HeroPart
    private lateinit var box: EditText
    private lateinit var count: TextView
    private lateinit var recentWord: TextView
    private val recents = mutableListOf<TextView>()
    private lateinit var line: PageLine
    private lateinit var list: RecyclerView
    private lateinit var results: Zone
    private var job: Job? = null
    private val collectionsFirst by lazy { intent.getBooleanExtra("collections", false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (matinee) buildMatinee() else buildClassic()
        afterBuild()
    }

    /** Classic: Android's search box and the TV's keyboard, the recent searches on the page line */
    private fun buildClassic() {
        // Android's own SearchView: its text box, its magnifier and its clear (X) button. The TV's keyboard
        // (Gboard) owns every key while it is up: ▼ ▲ ◀ ▶ move over its keys and Back closes it. Once it is
        // closed, the frame's zones take the remote. Nothing here reads keys before the keyboard (docs/search.md).
        // SearchView's text box takes Back before the keyboard and calls clearFocus(), a phone habit: on a
        // TV the remote would drop onto whatever Android finds first. Here Back closes the keyboard when it
        // is up (the IME says whether it was), and otherwise is the frame's Back (the menu).
        val sv = object : android.widget.SearchView(this) {
            override fun clearFocus() {
                if (!(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)) back()
            }
        }.apply {
            isIconifiedByDefault = false
            queryHint = when {
                pick -> "A movie or show you liked"
                collectionsFirst -> "Search collections, movies and shows"
                else -> "Search movies, shows, actors and collections"
            }
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            maxWidth = Int.MAX_VALUE
            // the caret sits at the end whenever the box gets the remote, so ▶ goes on to the clear (X)
            setOnQueryTextFocusChangeListener { _, has -> if (has) post { if (selected) box.selectAll() else box.setSelection(box.length()) } }
            setOnQueryTextListener(object : android.widget.SearchView.OnQueryTextListener {
                override fun onQueryTextChange(newText: String?) = false
                // the keyboard's Search key: the keyboard closes and the remote stays on the box (▼ goes on to
                // the results). A TV keyboard sends this on Back too, so it never moves the remote.
                override fun onQueryTextSubmit(query: String?): Boolean {
                    job?.cancel()
                    remember(box.text.toString())
                    (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)
                    job = lifecycleScope.launch { search(box.text.toString()) }
                    return true
                }
            })
        }
        box = sv.findViewById<EditText>(resources.getIdentifier("search_src_text", "id", "android")).apply {
            // OK on the box opens the keyboard, the way Leanback's SearchBar does it (an explicit show:
            // TV keyboards ignore the implicit one a plain EditText sends)
            @Suppress("DEPRECATION")
            setOnClickListener { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, InputMethodManager.SHOW_FORCED) }
        }
        // stock look: no tint, no own box or ring around it
        count = label("", 11f, Ui.MUTED)
        recentWord = label("Recent", 11f, Ui.MUTED)
        line = PageLine(this).add(sv, width = dp(380)).add(count, push = true).add(recentWord)
        hero = skin.hero(this)
        // the same rows as Home: same posters, same docking, same room under the last row
        list = rowsList(this, rows)
        setFrame(skin.browse(this, line, hero, list))
        // the zones (nav-spec.md): the search line over the result rows
        val lineZone = zone("line", line.view) { entry = { box } }
        results = rowsZone("results", list)
        stack(lineZone, results)
        // ▼ from the search line: the frame's rule for every page (the results' first card, once laid out). A new answer
        // forgets where the remote was in the old one (show, clearResults).
        zones(lineZone, lineZone, results)
    }

    /** Both looks: the last search, the words typed, mic words */
    private fun afterBuild() {
        // the last search is still there when you come back to Search
        val kept = if (pick) null else last
        // after the app was closed, the last search is asked again at once
        // words spoken into the remote's mic (the searchable screen's ACTION_SEARCH) win over the last search
        val spoken = spoken(intent)
        val again = if (pick || kept != null || spoken != null) null else prefs.getString("last_search", null)?.takeIf { it.length >= 2 }
        if (kept != null) {
            box.setText(kept.query)
            box.setSelection(kept.query.length)
            val shown = shownRows(kept.rows)
            rows.rows.addAll(shown)
            rows.swapIn(emptyList(), shown, Row::title)
            count.text = kept.count
        }

        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                // the TV's keyboard (Classic) typed over the selected words
                if (selected) selectAll(false)
                job?.cancel()
                // a letter typed by hand: the remote stays on the keyboard
                goWhenIn = false
                val q = s?.toString().orEmpty()
                // a new query: the rows on screen are narrowed in place to the titles that still match, never blanked;
                // OK fetches the fresh answer. Under 2 letters there is no search: clear.
                if (q.trim() != shownQuery) {
                    if (q.trim().length >= 2) narrow(q) else clearResults("")
                }
                // Classic: the fetch runs only on OK / the keyboard's Search key. Modern: once the typing pauses
                if (matinee) {
                    suggest()
                    askSuggestions(q.trim())
                    if (q.trim().length >= 2 && q.trim() != shownQuery) job = lifecycleScope.launch { kotlinx.coroutines.delay(TYPE_PAUSE_MS); search(q) }
                }
            }
        })
        kept?.rows?.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
        // the genres the add-ons can list ("game show" and the like), and the library's titles for the suggestions
        if (!pick) lifecycleScope.launch {
            val addons = Session.ensureAddons()
            genreCatalogs = offMain { addons.flatMap { it.genreCatalogs() }.filter { !matinee || it.first.type == "movie" || it.first.type == "series" } }
            val entries = Play.library.values.toList()
            library = offMain { readLibrary(entries) }
        }
        showRecent()
        if (again != null) {
            box.setText(again)
            box.setSelection(again.length)
            job?.cancel()
            job = lifecycleScope.launch { search(again) }
        }
        // the last search, back on a fresh visit: shown selected, so the first key starts a new one (an address bar's way)
        if (kept != null || again != null) selectAll(true)
        focusBox()
        spoken?.let { box.post { ask(it) } }
    }

    // ---- The Modern page (SearchLook.matinee) ----
    private lateinit var keys: dev.icaruslab.marquee.marquee.skin.LetterKeys
    private lateinit var keysPanel: android.widget.LinearLayout
    private lateinit var keysZone: Zone
    /** The search bar on the page line (Modern) */
    private lateinit var bar: View
    private lateinit var suggestHead: TextView
    private val suggestions = mutableListOf<TextView>()
    private val tabViews = mutableListOf<TextView>()
    /** Per tab: a source that can still add to it is out (its tab shows a turning arc) */
    private val busy = BooleanArray(TAB_NAMES.size)
    /** The tab picked: [TAB_TITLES], [TAB_PEOPLE] or [TAB_COLLECTIONS] */
    private var tab = TAB_TITLES
    /** A suggestion was picked: the remote goes to the first card as soon as one is in */
    private var goWhenIn = false
    /** Every row of the answer, before the tab picks from it */
    private var full: List<Row> = emptyList()
    /** The keyboard is out (the rows sit beside it) */
    private var typing = false
    /** Where the hero and the rows start with the keyboard put away */
    private var heroStart = -1
    private var rowsStart = -1

    private fun buildMatinee() {
        // the words typed: shown in a box on the page line, typed only by the app's keyboard (never the TV's)
        box = EditText(this).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            showSoftInputOnFocus = false
            isSingleLine = true
            textSize = 15f
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.MUTED)
            hint = if (pick) "A movie or show you liked" else "Titles, people, collections"
            background = round(Ui.SURFACE_2, 18, this@SearchActivity)
            setPadding(dp(14), dp(5), dp(14), dp(5))
            val d = androidx.core.content.ContextCompat.getDrawable(context, dev.icaruslab.marquee.R.drawable.ic_mq_search)!!.mutate()
            d.setTint(Ui.MUTED); d.setBounds(0, 0, dp(16), dp(16))
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = dp(8)
        }
        count = label("", 11f, Ui.MUTED)
        recentWord = label("")
        val tabRow = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        TAB_NAMES.forEachIndexed { i, n ->
            val t = skinTab(n, 14f).apply {
                setPadding(dp(12), dp(5), dp(12), dp(5))
                isSelected = i == tab
                // the remote on a tab shows it: the rows under it change at once
                // posted: focus can land here inside a layout pass (a focused card went away and Android hands focus to
                // the first focusable), and changing the rows then crashes the list
                setOnFocusChangeListener { v, has -> if (has) v.post { if (v.isFocused && tab != i) pickTab(i) } }
                setOnClickListener { pickTab(i) }
                visibility = if (i == TAB_TITLES) View.VISIBLE else View.GONE
            }
            tabViews += t
            tabRow.addView(t, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = dp(4) })
        }
        // the tabs sit on a dark see-through track, so they read over a bright picture as well as a dark one
        tabRow.background = round(Ui.PANEL, Ui.PILL_R, this, 1, Ui.CHIP_EDGE)
        tabRow.setPadding(dp(3), dp(3), dp(3), dp(3))
        // the search bar: the remote stops on it (◀ from the tabs), and OK on it brings the keyboard out
        bar = android.widget.FrameLayout(this).apply {
            isFocusable = true
            foreground = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(Ui.CLEAR, 18, this@SearchActivity, 3, Ui.TEXT))
                addState(intArrayOf(), round(Ui.CLEAR, 18, this@SearchActivity))
            }
            setOnClickListener { openKeys() }
            addView(box, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        line = PageLine(this).add(bar, width = dp(dev.icaruslab.marquee.marquee.skin.LetterKeys.WIDTH)).add(tabRow).add(count, push = true)
        hero = skin.hero(this)
        list = rowsList(this, rows)
        val frame = skin.browse(this, line, hero, list)
        // results start right under the tabs, so two rows show at once; the focused title's art stays behind them
        hero.view.visibility = View.GONE

        // down the left while typing: the keyboard, then the suggestions (or the recent searches)
        keys = dev.icaruslab.marquee.marquee.skin.LetterKeys(this) { type(it) }
        keysPanel = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(Ui.EDGE), dp(10), dp(KEYS_GAP), 0)
            clipChildren = false; clipToPadding = false
            addView(keys.view, android.widget.LinearLayout.LayoutParams(dp(dev.icaruslab.marquee.marquee.skin.LetterKeys.WIDTH), android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
            suggestHead = label("", 10f, Ui.MUTED, bold = true).apply { letterSpacing = 0.15f }
            addView(suggestHead, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16); bottomMargin = dp(4) })
            repeat(SUGGESTIONS) {
                val sv = label("", 14f, Ui.TEXT).apply {
                    isFocusable = true
                    isClickable = true
                    setPadding(dp(6), dp(4), dp(6), dp(4))
                    background = android.graphics.drawable.StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_focused), round(Ui.FILL_FOCUSED, 6, this@SearchActivity))
                        addState(intArrayOf(), round(android.graphics.Color.TRANSPARENT, 6, this@SearchActivity))
                    }
                    setOnClickListener { v -> (v.tag as? Tmdb.Suggestion)?.let { picked(it) } }
                    visibility = View.GONE
                }
                suggestions += sv
                addView(sv, android.widget.LinearLayout.LayoutParams(dp(dev.icaruslab.marquee.marquee.skin.LetterKeys.WIDTH), android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        }
        val page = android.widget.FrameLayout(this)
        page.addView(frame, match())
        page.addView(keysPanel, android.widget.FrameLayout.LayoutParams(dp(Ui.EDGE + dev.icaruslab.marquee.marquee.skin.LetterKeys.WIDTH + KEYS_GAP), android.widget.FrameLayout.LayoutParams.MATCH_PARENT).apply {
            topMargin = dp(Ui.LINE_TOP + Ui.LINE_H)
        })
        setFrame(page)

        // the zones: the keyboard (and suggestions) on the left, the tabs on the line, the rows
        val lineZone = zone("line", line.view) { entry = { bar } }
        keysZone = zone("keys", keysPanel) { entry = { keys.first } }
        results = rowsZone("results", list)
        // ▲ (from the keyboard, the tabs or the top row) and Back from the results always land on the search bar,
        // never on a remembered tab; OK on the bar brings the keyboard out. ◀ past the first card opens the side menu
        val toBar = Exit.Do { bar.requestFocus() }
        keysZone.up = toBar
        keysZone.right = Exit.To { results }
        lineZone.up = toBar
        lineZone.down = Exit.To { results }
        results.up = toBar
        results.back = toBar
        zones(keysZone, keysZone, lineZone, results)
        // the keyboard steps aside once the remote is on the rows or the tabs, and comes back with it
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null) return@addOnGlobalFocusChangeListener
            when {
                keysZone.contains(now) -> typingOn(true)
                results.contains(now) -> typingOn(false)
            }
        }
        list.post { typingOn(true) }
    }

    /** The keyboard out (the hero and rows beside it) or put away (the page at full width) */
    private fun typingOn(on: Boolean) {
        val h = hero.view.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return
        val r = list.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return
        if (heroStart < 0) { heroStart = h.marginStart; rowsStart = r.marginStart }
        if (on == typing) return
        typing = on
        val shift = if (on) dp(dev.icaruslab.marquee.marquee.skin.LetterKeys.WIDTH + KEYS_GAP) else 0
        h.marginStart = heroStart + shift
        r.marginStart = rowsStart + shift
        hero.view.layoutParams = h
        list.layoutParams = r
        keysPanel.visibility = if (on) View.VISIBLE else View.GONE
    }

    /** The keyboard comes out and takes the remote */
    private fun openKeys() {
        typingOn(true)
        keysPanel.post { focus(keysZone) }
    }

    /** Where the remote goes to type: the box (Classic) or the keyboard (Modern) */
    private fun focusBox() { if (matinee) openKeys() else box.requestFocus() }

    /** A key of the app's keyboard (or a hardware key): the words change and are searched once the typing pauses */
    private fun type(k: String) {
        val replace = selected
        selectAll(false)
        val now = if (replace) "" else box.text.toString()
        val next = when (k) {
            dev.icaruslab.marquee.marquee.skin.LetterKeys.DELETE -> now.dropLast(1)
            dev.icaruslab.marquee.marquee.skin.LetterKeys.CLEAR -> ""
            " " -> if (now.isEmpty() || now.endsWith(" ")) now else "$now "
            else -> now + k
        }
        if (next != box.text.toString()) { box.setText(next); box.setSelection(next.length) }
    }

    /** The words in the box are selected: the next key replaces them */
    private var selected = false

    /**
     * Selects the words in the box (or lets them go). Modern draws the selection itself (its box never takes the
     * remote); Classic's box selects them when it gets the remote, and the TV's keyboard replaces them.
     */
    private fun selectAll(on: Boolean) {
        if (on == selected || (on && box.text.isEmpty())) return
        selected = on
        val t = box.text
        t.getSpans(0, t.length, android.text.style.BackgroundColorSpan::class.java).forEach { t.removeSpan(it) }
        if (on && matinee) t.setSpan(android.text.style.BackgroundColorSpan(Ui.TEXT_SELECTED), 0, t.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }

    /** A suggestion or a recent search: those words, searched now, the remote on the results */
    private fun searchNow(q: String) {
        selectAll(false)
        box.setText(q); box.setSelection(q.length)
        remember(q)
        job?.cancel()
        // the keyboard steps aside and the remote goes to the first card as soon as one is in
        goWhenIn = true
        job = lifecycleScope.launch { search(q) }
    }

    /** Letters, digits, space and delete from a keyboard or the remote's number keys type into the Modern box */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (matinee && event.action == KeyEvent.ACTION_DOWN) {
            val c = event.unicodeChar.takeIf { it != 0 }?.toChar()?.lowercaseChar()
            val k = when {
                event.keyCode == KeyEvent.KEYCODE_DEL -> dev.icaruslab.marquee.marquee.skin.LetterKeys.DELETE
                c != null && (c.isLetterOrDigit() || c == ' ') -> c.toString()
                else -> null
            }
            if (k != null) { type(k); if (!typing) openKeys(); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * The suggestions under the keyboard, with nothing typed the recent searches. One list that only grows: a
     * suggestion on screen keeps its place while the letters still fit it, and new ones join below, best first: your
     * own searches, titles from your library (watched, in progress, on your list; the latest first), the add-ons'
     * answers, and last TMDB, once the add-ons have answered, for the places still empty. A genre the add-ons list
     * whose name the letters start ("game sh": Game-Show) goes on top, then a character or person whose name they fit
     * ("cartman": Eric Cartman, "rob lowe": Rob Lowe) as soon as they are found. OK searches a word, opens a person's
     * page, or opens the show or film a character is in.
     */
    private fun suggest() {
        if (!matinee) return
        val q = box.text.toString().trim()
        val words: List<Tmdb.Suggestion> = if (q.isEmpty()) history().take(SUGGESTIONS).map { Tmdb.Suggestion(it, "") } else {
            // a genre the letters start leads: it is what "game show" asks for, more than a title holding those words
            val genres = genreNames().filter { q.length >= 3 && genreKey(it).startsWith(genreKey(q)) }.map { Tmdb.Suggestion(it, "Genre") }
            val kept = shownSuggestions.filter { fits(it.text, q) }
            // characters and people lead once found: those already shown keep their place, new ones follow them
            val named = (kept.filter { it.kind in NAMED } + whoFor(q)).distinctBy { norm(it.text) }.take(NAMED_MAX)
            val mine = history().filter { fits(it, q) }.map { Tmdb.Suggestion(it, "") } +
                library.filter { fits(it.text, q) }
            val found = full.filter { it.kind != "pending" && it.kind != GENRE }.flatMap { it.items }.filter { fits(it.name, q) }
                .map { Tmdb.Suggestion(it.name, kindName(it.type)) }
            // TMDB fills in only once the add-ons' answer for these letters is in, so it never pushes theirs out
            val titlesIn = shownQuery == q && !busy[TAB_TITLES]
            val fromTmdb = if (titlesIn) tmdbSuggestions?.takeIf { it.first == q }?.second.orEmpty().filter { fits(it.text, q) && it.kind !in NAMED } else emptyList()
            (genres + named + kept.filter { it.kind !in NAMED } + mine + found + fromTmdb).filter { it.text.isNotBlank() }.distinctBy { norm(it.text) }.take(SUGGESTIONS)
        }
        shownSuggestions = if (q.isEmpty()) emptyList() else words
        // suggestion checks (debug builds): every list as it is drawn
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) Timber.tag("MarqueeSuggest").i("\"$q\": ${words.joinToString(" | ") { "${it.text}/${it.kind}" }}")
        suggestHead.text = when { words.isEmpty() -> ""; q.isEmpty() -> "RECENT"; else -> "SUGGESTIONS" }
        suggestions.forEachIndexed { i, v ->
            val w = words.getOrNull(i)
            v.tag = w
            v.visibility = if (w == null) View.GONE else View.VISIBLE
            if (w != null) v.text = if (w.kind.isEmpty()) boldMatch(w.text, q) else android.text.SpannableStringBuilder(boldMatch(w.text, q)).apply {
                val at = length
                append("  ").append(w.kind)
                setSpan(android.text.style.ForegroundColorSpan(Ui.MUTED), at, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.RelativeSizeSpan(0.8f), at, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** The characters (first) and people found for these letters whose names they fit, once their answers are in */
    private fun whoFor(q: String): List<Tmdb.Suggestion> =
        (characters?.takeIf { it.first == q }?.second.orEmpty() + tmdbSuggestions?.takeIf { it.first == q }?.second.orEmpty().filter { it.kind == "Person" })
            .filter { fits(it.text, q) }

    /** OK on a suggestion: a person's page, the show or film a character is in, or else those words searched */
    private fun picked(s: Tmdb.Suggestion) {
        // suggestion checks (debug builds): what OK on a suggestion opens
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) Timber.tag("MarqueeSuggest").i("picked ${s.text}/${s.kind} id=${s.id} imdb=${s.imdb}")
        when {
            s.kind == "Person" && s.id > 0 -> { remember(s.text); PersonActivity.open(this, Tmdb.Person(s.text, "", s.photo, s.id)) }
            s.kind == "Character" && s.imdb.isNotEmpty() -> lifecycleScope.launch {
                val title = Tmdb.title(s.imdb)
                if (title == null) searchNow(s.text) else { remember(s.text); Session.open(this@SearchActivity, title) }
            }
            else -> searchNow(s.text)
        }
    }

    /** The suggestions on screen (for the letters typed now) */
    private var shownSuggestions: List<Tmdb.Suggestion> = emptyList()

    /** A name fits the letters typed when they start one of its words: "super t" fits "Super Troopers", "su" not "Pursuit" */
    private fun fits(name: String, q: String): Boolean = norm(q).let { n -> n.isNotEmpty() && " ${norm(name)}".contains(" $n") }

    /** Your account's library, the latest first: what you watched, are watching and put on your list (read once, off the main thread) */
    private var library: List<Tmdb.Suggestion> = emptyList()

    private fun readLibrary(entries: List<org.json.JSONObject>): List<Tmdb.Suggestion> = entries
        .sortedByDescending { e -> e.optJSONObject("state")?.optString("lastWatched").orEmpty().ifEmpty { e.optString("_mtime") } }
        .map { Tmdb.Suggestion(it.optString("name"), kindName(Session.typeOf(it))) }

    private fun kindName(type: String) = when (type) { "movie" -> "Film"; "series" -> "Show"; else -> "" }

    // ---- Genres: words that name a genre an add-on lists ("game show" is the add-on's "Game-Show") ----

    /** The add-ons' catalogs that list one genre, and their genre names */
    private var genreCatalogs: List<Pair<Catalog, List<String>>> = emptyList()

    private fun genreNames(): List<String> = genreCatalogs.flatMap { it.second }.distinctBy { genreKey(it) }

    /** A genre's name as words, each one singular: "Game-Show", "game shows" and "Game show" are all "game show" */
    private fun genreKey(s: String) = norm(s).split(' ').filter { it.isNotEmpty() }.joinToString(" ") { w ->
        when {
            w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
            w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
            else -> w
        }
    }

    /** The genre the words name, as the add-ons spell it, or null */
    private fun genreOf(q: String): String? = genreKey(q).takeIf { it.isNotEmpty() }?.let { k -> genreNames().firstOrNull { genreKey(it) == k } }

    /** The titles the add-ons list under [genre], each once, in the add-ons' order */
    private suspend fun genreTitles(genre: String): List<Item> = coroutineScope {
        genreCatalogs.filter { (_, names) -> names.any { genreKey(it) == genreKey(genre) } }.map { (c, names) ->
            async {
                val name = names.first { genreKey(it) == genreKey(genre) }
                val extra = "genre=" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")
                withTimeoutOrNull(15_000) {
                    try {
                        Api.read(c.addon.url("catalog", c.type, c.id, extra)) { j -> j.optJSONArray("metas").objects()
                            .map(Item::from).filter { it.id.isNotEmpty() }
                            .map { if (it.type.isEmpty()) it.copy(type = c.type) else it } }
                    } catch (err: Exception) { LogFile.failed("SearchActivity.genreTitles", err); null } // why: no answer leaves this part out; the screen shows what it has
                }.orEmpty()
            }
        }.awaitAll().flatten().distinctBy { it.id }
    }

    /** TMDB's suggestions and the letters they are for */
    private var tmdbSuggestions: Pair<String, List<Tmdb.Suggestion>>? = null
    /** The characters found and the letters they are for */
    private var characters: Pair<String, List<Tmdb.Suggestion>>? = null
    private var suggestJob: Job? = null

    /**
     * Asks TMDB (titles and people, 2 letters or more) and the character list (3 or more) once the typing pauses;
     * each shows when it comes, if the letters still match
     */
    private fun askSuggestions(q: String) {
        suggestJob?.cancel()
        if (q.length < 2 || (tmdbSuggestions?.first == q && (q.length < CHARACTER_MIN || characters?.first == q))) return
        suggestJob = lifecycleScope.launch {
            kotlinx.coroutines.delay(SUGGEST_PAUSE_MS)
            if (tmdbSuggestions?.first != q) launch {
                val got = try { Tmdb.suggest(q, SUGGESTIONS) } catch (err: Exception) { LogFile.failed("SearchActivity.askSuggestions", err); emptyList() }
                if (box.text.toString().trim() == q) { tmdbSuggestions = q to got; suggest() }
            }
            if (q.length >= CHARACTER_MIN && Tmdb.enabled && characters?.first != q) launch {
                val got = Characters.suggest(q, NAMED_MAX)
                if (box.text.toString().trim() == q) { characters = q to got; suggest() }
            }
        }
    }

    /** [name] with the first place it holds [q] in bold (case and punctuation aside) */
    private fun boldMatch(name: String, q: String): CharSequence {
        val at = if (q.isEmpty()) -1 else name.lowercase().indexOf(q.lowercase())
        if (at < 0) return name
        return android.text.SpannableString(name).apply {
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at, at + q.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * The rows the picked tab shows, from every row of the answer ([full] keeps them all). Movies and Shows keep each
     * row's titles of that kind (a person's work, the titles matching); Collections keeps the collections rows.
     * The tabs' counts are painted here too; a tab with nothing in it is hidden (All always shows).
     */
    private fun shownRows(all: List<Row>): List<Row> {
        if (!matinee) return all
        full = all
        // a person's rows ("Zendaya · Starring", and the row saying people are still coming); collections; the rest are titles
        fun person(r: Row) = r.title.contains(" · ")
        fun collection(r: Row) = r.kind == "collections" || r.title == COLLECTIONS_PENDING
        val byTab = listOf(all.filter { !person(it) && !collection(it) }, all.filter(::person), all.filter(::collection))
        val counts = IntArray(byTab.size) { t -> byTab[t].filter { it.kind != "pending" }.flatMap { it.items }.distinctBy { it.id }.size }
        paintTabs(counts)
        // a tab that emptied: back to Movies & Shows
        if (tab != TAB_TITLES && counts[tab] == 0 && !busy[tab]) { tab = TAB_TITLES; tabViews.forEachIndexed { i, t -> t.isSelected = i == tab } }
        return byTab[tab]
    }

    /**
     * The tabs as the search stands: a tab whose sources are still out shows with a turning arc (and its count so
     * far); once they are in it shows its count, or hides when it found nothing (All always shows)
     */
    private var lastCounts = IntArray(TAB_NAMES.size)
    private fun paintTabs(counts: IntArray = lastCounts) {
        lastCounts = counts
        tabViews.forEachIndexed { i, t ->
            t.text = tabText(TAB_NAMES[i], counts[i])
            t.visibility = if (i == TAB_TITLES || counts[i] > 0 || busy[i]) View.VISIBLE else View.GONE
            val arc = t.compoundDrawablesRelative[2] as? dev.icaruslab.marquee.marquee.skin.Spinner
            if (busy[i] && arc == null) {
                val a = dev.icaruslab.marquee.marquee.skin.Spinner(dp(11), Ui.MUTED)
                t.compoundDrawablePadding = dp(7)
                t.setCompoundDrawablesRelative(null, null, a, null)
                a.start()
            } else if (!busy[i] && arc != null) {
                arc.stop()
                t.setCompoundDrawablesRelative(null, null, null, null)
            }
        }
    }

    private fun tabText(name: String, n: Int): CharSequence {
        if (n <= 0) return name
        val s = android.text.SpannableStringBuilder(name).append("  ")
        val at = s.length
        s.append(n.toString())
        s.setSpan(android.text.style.RelativeSizeSpan(0.8f), at, s.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    /** A tab picked: the rows change in place (swapIn), the remote stays on the tab */
    private fun pickTab(i: Int) {
        tab = i
        tabViews.forEachIndexed { j, t -> t.isSelected = j == i }
        val next = shownRows(full)
        val before = rows.rows.toList()
        rows.rows.clear()
        rows.rows.addAll(next)
        rows.swapIn(before, next, Row::title)
        forget(results)
        list.scrollToPosition(0)
        next.firstOrNull { it.kind != "pending" }?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
    }

    /** The query of an ACTION_SEARCH intent (the remote's mic), or null */
    private fun spoken(i: Intent?): String? =
        i?.takeIf { it.action == Intent.ACTION_SEARCH }?.getStringExtra(android.app.SearchManager.QUERY)?.trim()?.takeIf { it.isNotEmpty() }

    /** Spoken again while Search is open: the new words replace the old and are searched, on this same screen */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        spoken(intent)?.let { ask(it) }
    }

    /** Words from the mic: into the box, searched at once, keyboard closed, the remote on the box */
    private fun ask(q: String) {
        Timber.tag("MarqueeVoice").i("search intent (${q.length} chars)")
        selectAll(false)
        box.setText(q)
        box.setSelection(q.length)
        focusBox()
        remember(q)
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)
        job?.cancel()
        job = lifecycleScope.launch { search(q) }
    }

    /** The remote's Search key while Search is open: the remote goes to the box and its keyboard opens */
    fun searchKey() {
        if (matinee) { openKeys(); return }
        box.requestFocus()
        box.post {
            @Suppress("DEPRECATION")
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(box, InputMethodManager.SHOW_FORCED)
        }
    }

    override fun downState(): String =
        "rows=${rows.rows.size} children=${list.childCount} layoutReq=${list.isLayoutRequested} pending=${list.hasPendingAdapterUpdates()} " +
            "firstVis=${(list.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)?.findFirstVisibleItemPosition()} count='${count.text}'"

    /** Each search's number: the newest one owns the count line */
    private var searches = 0

    /** The query whose results are on screen */
    private var shownQuery = ""

    private fun clearResults(status: String) {
        shownQuery = ""
        busy.fill(false)
        if (matinee) shownRows(emptyList())
        forget(results)
        val before = rows.rows.toList()
        rows.rows.clear()
        rows.swapIn(before, emptyList(), Row::title)
        hero.clear()
        count.text = status
    }

    /**
     * Keeps the rows on screen whose titles hold every word typed (Backspace widens the query, so all stay).
     * If nothing would be left, the rows stay as they are until the fetch lands: the screen never goes empty.
     */
    private fun narrow(q: String) {
        val words = norm(q).split(' ').filter { it.isNotEmpty() }
        val before = rows.rows.toList()
        if (before.isEmpty() || words.isEmpty()) return
        val next = before.mapNotNull { r ->
            val keep = r.items.filter { holds(it.name, words) }
            if (keep.isEmpty()) null else if (keep.size == r.items.size) r else r.copy(items = keep)
        }
        if (next.isEmpty() || next == before) return
        rows.rows.clear()
        rows.rows.addAll(next)
        rows.swapIn(before, next, Row::title)
        if (list.focusedChild == null) next.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
    }

    /** A title's name holds every word typed (narrowing, and the cards that stay as an answer comes in) */
    private fun holds(name: String, words: List<String>) = norm(name).let { n -> words.all { it in n } }

    /**
     * The rows as they come in, made steady against [before], the rows on screen: what is shown never moves or goes
     * while the letters still fit it. A row already on screen keeps its place, and its cards whose names still hold
     * every word keep theirs, first; the answer's other cards join after them. New rows go after the rows shown.
     */
    private fun steady(before: List<Row>, next: List<Row>, q: String): List<Row> {
        val words = norm(q).split(' ').filter { it.isNotEmpty() }
        val shown = before.filter { it.kind != "pending" }
        if (shown.isEmpty() || words.isEmpty()) return next
        val merged = next.map { r ->
            val was = shown.firstOrNull { it.title == r.title && it.kind == r.kind } ?: return@map r
            val stay = was.items.filter { holds(it.name, words) }
            if (stay.isEmpty()) r else r.copy(items = stay + r.items.filter { n -> stay.none { it.id == n.id } })
        }
        val order = shown.map { it.title }
        val (kept, added) = merged.partition { it.title in order }
        return kept.sortedBy { order.indexOf(it.title) } + added
    }

    /** OK on a result: open it, or (picking for Discover) bring it back */
    private fun opened(item: Item) {
        // back from the title, keys add on to the search that found it
        selectAll(false)
        remember(box.text.toString())
        if (!pick) { Session.open(this, item); return }
        setResult(RESULT_OK, Intent().putExtra(PICKED_ID, item.id).putExtra(PICKED_TYPE, item.type).putExtra(PICKED_NAME, item.name))
        finish()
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
        if (matinee) { suggest(); return }
        for (r in recents) line.view.removeView(r)
        recents.clear()
        val past = history().take(RECENT_SHOWN)
        recentWord.visibility = if (past.isEmpty()) View.GONE else View.VISIBLE
        for (q in past) {
            val chip = pill(listOf(q), sizeSp = 11f).apply {
                setPadding(dp(9), dp(3), dp(9), dp(3))
                setOnClickListener { box.setText(q); box.setSelection(q.length); remember(q); job?.cancel(); job = lifecycleScope.launch { search(q); goToResults() } }
                // Hold OK forgets it
                setOnLongClickListener { saveHistory(history().filterNot { it == q }); showRecent(); recents.firstOrNull()?.requestFocus() ?: focusBox(); true }
            }
            recents += chip
            line.add(chip)
        }
    }

    private suspend fun search(text: String) {
        val q = text.trim()
        // the old answer is gone already (afterTextChanged); the new one comes in row by row, best first
        val fresh = mutableListOf<Row>()
        // the last query's rows (already narrowed to the letters typed) stay until a row of the same kind arrives:
        // each add-on's answer shows the moment it is in, never waiting for the others. People and collections
        // come after, in rows of their own that say they are still searching
        val held = if (q.length >= 2) rows.rows.filter { it.kind != "pending" } else emptyList()
        var titlesIn = false
        // the sources still out: a row each, of pulsing cards, until their answer takes its place
        var peopleOut = !pick && q.length >= 3
        var collectionsOut = !pick && q.length >= 2
        // shown once a title row is in: until then there is nothing to wait beside, and Down stays on the box
        fun pending(): List<Row> = if (fresh.isEmpty()) emptyList() else buildList {
            if (collectionsOut) add(Row(COLLECTIONS_PENDING, waiting(4), wide = true, kind = "pending"))
            if (peopleOut) add(Row(PEOPLE_PENDING, waiting(6), kind = "pending"))
        }
        suspend fun show(done: Boolean) {
            val kept = if (titlesIn) emptyList() else held.filter { h -> fresh.none { it.title == h.title } }
            val all = fresh + kept + (if (done) emptyList() else pending())
            // ranking reads every title's name: off the main thread, so typing never waits on it
            val before = rows.rows.toList()
            // what is on screen stays put; the answer's new cards and rows join after it
            val next = steady(before, shownRows(offMain { ranked(all, q) }), q)
            rows.rows.clear()
            rows.rows.addAll(next)
            rows.swapIn(before, next, Row::title)
            // C5 check (debug builds): the rows as they stand, below the fold too
            if (dev.icaruslab.marquee.BuildConfig.DEBUG) Timber.tag("MarqueeRows").i("search \"$q\" rows: ${next.joinToString(" | ") { it.title }}")
            // a new answer starts at its first row, and the remote's spot in the old one is forgotten
            if (list.focusedChild == null) { list.scrollToPosition(0); forget(results) }
            // until the remote reaches a result, the hero shows the first one
            if (list.focusedChild == null) next.firstOrNull { it.kind != "pending" }?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
            if (matinee) suggest()
            if (goWhenIn && next.any { it.kind != "pending" }) { goWhenIn = false; goToResults() }
        }
        shownQuery = q
        val gen = ++searches
        if (q.length < 2) { busy.fill(false); count.text = ""; show(true); if (!pick) { last = null; prefs.edit().remove("last_search").apply() }; return }
        // Modern: films and shows only (live TV channels are not searched here)
        val catalogs = Session.ensureAddons().flatMap { it.searchCatalogs() }.filter { !matinee || it.type == "movie" || it.type == "series" }
        // the add-ons still out (Movies & Shows); people and collections have a tab each
        var titlesLeft = catalogs.size
        fun paintBusy() {
            if (gen != searches || !matinee) return
            busy[TAB_TITLES] = titlesLeft > 0
            busy[TAB_PEOPLE] = peopleOut
            busy[TAB_COLLECTIONS] = collectionsOut
            paintTabs()
        }
        paintBusy()
        val extra = "search=" + URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val coroutineScope = lifecycleScope
        // movie collections too ("thor" finds the Thor Collection); first when you came from Collections
        val collections = coroutineScope.async { if (pick) emptyList() else withTimeoutOrNull(15_000) { Collections.search(q) }.orEmpty() }
        // people too ("vidya balan" finds her work): Starring, Supporting, Directed by, Appearances
        val people = coroutineScope.async { if (pick) null else withTimeoutOrNull(20_000) { Tmdb.people(q) } }
        // "Searching 3 of 5": each source counts once its answer is in, in whatever order they come
        var answered = 0
        val sources = catalogs.size + (if (pick) 0 else 2)
        // a search replaced by a newer one never writes over the newer one's count
        var finished = false
        fun paintCount() { if (gen == searches && !finished) count.text = "Searching $answered of $sources" }
        paintCount()
        var found = 0
        suspend fun addCollections(items: List<Item>) {
            if (items.isEmpty()) return
            fresh.add(Row("Collections", items, wide = true, kind = "collections"))
            show(false)
            found += items.size
        }
        // answers are drawn in the order they arrive, so a slow add-on never holds back a fast one
        val arrived = kotlinx.coroutines.channels.Channel<Pair<Catalog, List<Item>?>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        catalogs.forEach { c ->
            coroutineScope.launch {
                val got = try {
                    withTimeoutOrNull(15_000) {
                        try {
                            Api.read(c.addon.url("catalog", c.type, c.id, extra)) { j -> j.optJSONArray("metas").objects()
                                .map(Item::from).filter { it.id.isNotEmpty() }
                                .map { if (it.type.isEmpty()) it.copy(type = c.type) else it }.let { exactFirst(it, q) } }
                        } catch (err: Exception) { LogFile.failed("SearchActivity.addCollections", err); null } // why: no answer leaves this part out; the screen shows what it has
                    }
                } finally { answered++; paintCount() }
                arrived.send(c to got)
            }
        }
        // words that name a genre ("game show"): what the add-ons list under it, in a row of its own that leads
        val genre = if (pick) null else genreOf(q)
        val genreJob = genre?.let { g ->
            coroutineScope.launch {
                val items = genreTitles(g)
                if (gen != searches || items.isEmpty()) return@launch
                fresh.add(Row(g, items, kind = GENRE))
                found += items.size
                show(false)
            }
        }
        if (!pick) {
            collections.invokeOnCompletion { list.post { answered++; paintCount() } }
            people.invokeOnCompletion { list.post { answered++; paintCount() } }
        }
        // the year and rating under each poster fill in on the card itself (Session.caption), never before the row shows
        repeat(catalogs.size) {
            val (c, answer) = arrived.receive()
            titlesLeft--
            paintBusy()
            val items = answer ?: return@repeat
            if (items.isEmpty()) return@repeat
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
        titlesIn = true
        show(false)
        paintBusy()
        val cs = collections.await()
        collectionsOut = false
        paintBusy()
        if (cs.isEmpty()) show(false) else addCollections(cs)
        val who = people.await()
        peopleOut = false
        paintBusy()
        val rows = who?.rows.orEmpty()
        // a person's name with no title of that exact name: their work comes first and the add-ons'
        // word matches ("Where Is Vidya Balan?") go in one row under it; else people rows follow as before
        genreJob?.join()
        val titled = fresh.filter { it.kind != "collections" && it.kind != GENRE }
        val exact = titled.any { r -> r.items.any { norm(it.name) == norm(q) } }
        Timber.tag("Marquee").i("search \"$q\": rows=${fresh.map { "${it.title}:${it.items.size}" }} people=${who?.rows?.size} strong=${who?.strong} exact=$exact held=${held.isNotEmpty()}")
        if (who != null && who.strong && !exact && rows.isNotEmpty()) {
            val matches = titled.flatMap { it.items }.distinctBy { it.id }
            // the person's rows, then the word matches, then any collections
            val others = fresh.filter { it.kind == "collections" || it.kind == GENRE }
            fresh.clear()
            fresh.addAll(rows)
            if (matches.isNotEmpty()) fresh.add(Row("Titles matching “$q”", matches))
            fresh.addAll(others)
            found = fresh.sumOf { it.items.size }
        } else if (!exact || who?.strong == true) {
            // a loose name match ("300" finds André 3000) only when no title is called what you typed; a strong match
            // (the typed words are nearly the person's whole name) always shows, a same-named title only leads it
            for (r in rows) { fresh.add(r); found += r.items.size }
        }
        finished = true
        show(true)
        Timber.tag("Marquee").i("search \"$q\": shown=${this.rows.rows.map { "${it.title}:${it.items.size}" }} found=$found")
        count.text = if (found == 0) "Nothing found for “$q”" else "$found ${if (found == 1) "result" else "results"}"
        // Modern: the tabs carry the counts; the line only speaks when nothing was found
        if (matinee && found > 0) count.text = ""
        if (!pick) { last = Kept(q, offMain { ranked(fresh.toList(), q) }, count.text.toString()); prefs.edit().putString("last_search", q).apply() }
    }

    /**
     * Row order: a genre the words name; then the row holding the title you typed exactly (the film "300"), else
     * Movies; then a person's rows; then Shows and other titles, then Collections. Collections never lead.
     */
    private fun ranked(rows: List<Row>, q: String): List<Row> {
        // the genre the words name leads: that is what was asked for
        val genre = rows.filter { it.kind == GENRE }
        if (genre.isNotEmpty()) return genre + ranked(rows - genre.toSet(), q)
        val n = norm(q)
        // each row asked once: a sort asks for its key on every comparison, and a big row is thousands of names
        val exactRows = rows.filter { r -> r.kind != "collections" && r.items.any { norm(it.name) == n || norm("${it.name} ${it.year}") == n } }.toSet()
        val person = rows.filter { it.title.contains(" · ") }
        if (person.isNotEmpty() && rows.indexOf(person.first()) == 0) return rows // strong person search: their work leads, as built
        val titles = (rows - person.toSet()).sortedBy { r ->
            when {
                r in exactRows -> 0
                r.kind == "collections" || r.title == COLLECTIONS_PENDING -> 3
                r.title == "Movies" -> 1
                else -> 2
            }
        }
        // people (and the row saying they're still coming) second, under the first row: the screen shows two rows, and
        // the cue must be on it
        val at = minOf(1, titles.size)
        return titles.take(at) + person + titles.drop(at)
    }

    /** The title you typed exactly ("venom the last dance" = "Venom: The Last Dance") comes first; the rest keep the add-on's order */
    private fun norm(s: String) = s.lowercase().replace(NON_WORD, " ").trim()

    private fun exactFirst(items: List<Item>, q: String): List<Item> {
        val n = norm(q)
        // each title's key worked out once (a sort asks for it on every comparison)
        val (hit, rest) = items.partition { norm(it.name) == n || norm("${it.name} ${it.year}") == n }
        return hit + rest
    }

    /**
     * The keyboard's Search key, or a recent search: the keyboard closes (the standard IME call)
     * and the remote goes to the first result through the frame's results zone.
     */
    private fun goToResults() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)
        if (rows.rows.isNotEmpty()) list.post { focus(results) }
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }

    companion object {
        /** The rows that stand for sources still searching: their names say so, their cards pulse */
        private const val PEOPLE_PENDING = "Starring · Supporting   ◌ searching people…"
        private const val COLLECTIONS_PENDING = "Collections   ◌ searching…"
        private fun waiting(n: Int) = List(n) { Item(id = "waiting-$it", type = RowPlan.TYPE, name = "", poster = "", background = "", description = "", year = "") }

        /** Discover's + Add a title: OK on a poster returns it */
        const val PICK = "pick"
        const val PICKED_ID = "picked_id"
        const val PICKED_TYPE = "picked_type"
        const val PICKED_NAME = "picked_name"
        private const val RECENT_SHOWN = 3
        /** Modern: the typing pause after which the words are searched, in ms */
        private const val TYPE_PAUSE_MS = 250L
        /** Modern: the typing pause before TMDB is asked for suggestions, in ms */
        private const val SUGGEST_PAUSE_MS = 200L
        /** Modern: the suggestions under the keyboard, and the room between the keyboard and the rows (dp) */
        private const val SUGGESTIONS = 5
        /** Modern: the suggestions that name someone (a character or a person), at most [NAMED_MAX] of them on top */
        private val NAMED = setOf("Character", "Person")
        private const val NAMED_MAX = 2
        /** Modern: the letters typed before characters are looked for (two letters name too many) */
        private const val CHARACTER_MIN = 3
        private const val KEYS_GAP = 24
        /** A row of the genre the words name */
        private const val GENRE = "genre"
        private const val TAB_TITLES = 0
        private const val TAB_PEOPLE = 1
        private const val TAB_COLLECTIONS = 2
        /** Everything but letters and digits, compiled once: names are compared thousands of times a search */
        private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
        private val TAB_NAMES = listOf("Movies & Shows", "People", "Collections")

        /** The last search and its rows, while the app runs: Search opens showing them */
        private class Kept(val query: String, val rows: List<Row>, val count: String)
        private var last: Kept? = null
    }
}
