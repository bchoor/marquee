package dev.icaruslab.marquee.marquee

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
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
import kotlinx.coroutines.joinAll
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
                // new words: a card the words don't fit leaves at once, so nothing found for older words stays under
                // them. Under 2 letters there is no search: clear.
                if (q.trim().length < 2) { if (q.trim() != shownQuery) { searches++; commit(Page("", emptyList())) } }
                else if (norm(q) != norm(shownQuery)) narrow(q.trim())
                // Classic: the fetch runs only on OK / the keyboard's Search key. Modern: once the typing pauses
                if (matinee) {
                    suggest()
                    askSuggestions(q.trim())
                    if (q.trim().length >= 2 && q.trim() != shownQuery) job = lifecycleScope.launch { kotlinx.coroutines.delay(TYPE_PAUSE_MS); search(q) }
                }
            }
        })
        // the last search's page, exactly as it was
        if (kept != null) { searches++; commit(kept) } else hero.clear()
        // a page that came in while the remote was on the results is drawn as the remote leaves them
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null || results.contains(now)) return@addOnGlobalFocusChangeListener
            val p = waiting
            if (p != null) list.post { if (waiting === p) commit(p) }
            // a row that came in below while the remote was on the results goes to its place
            else if (inOrder(onPage) != onPage) list.post { draw(inOrder(onPage), fresh = false) }
        }
        // the genres the add-ons can list ("game show" and the like), and the library's titles for the suggestions
        if (pick) genresReady.complete(Unit) else lifecycleScope.launch {
            try {
                val addons = Session.ensureAddons()
                genreCatalogs = offMain { addons.flatMap { it.genreCatalogs() }.filter { !matinee || it.first.type == "movie" || it.first.type == "series" } }
            } finally { genresReady.complete(Unit) }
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
            setOnClickListener { selectAll(false); openKeys() }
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
        // ▶ from the keyboard: the first card of the first row, always
        keysZone.right = Exit.Do { focusCard(list, 0, 0) }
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
            val found = full.filter { it.kind != GENRE }.flatMap { it.items }.filter { fits(it.name, q) }
                .map { Tmdb.Suggestion(it.name, kindName(it.type)) }
            // TMDB fills in only once the add-ons' answer for these letters is in, so it never pushes theirs out
            val titlesIn = shownQuery == q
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
        // each row's tab is its kind: a person's rows, collections, and the rest are titles
        val byTab = List(TAB_NAMES.size) { t -> all.filter { tabOf(it) == t } }
        val counts = IntArray(byTab.size) { t -> byTab[t].flatMap { it.items }.distinctBy { it.id }.size }
        paintTabs(counts)
        // a tab this answer left empty: back to Movies & Shows
        if (tab != TAB_TITLES && counts[tab] == 0) { tab = TAB_TITLES; tabViews.forEachIndexed { i, t -> t.isSelected = i == tab } }
        return byTab[tab]
    }

    /**
     * The tabs as the search stands: a tab whose sources are still out shows with a turning arc (and its count so
     * far); once they are in it shows its count, or hides when it found nothing (All always shows)
     */
    private fun paintTabs(counts: IntArray) {
        tabViews.forEachIndexed { i, t ->
            t.text = tabText(TAB_NAMES[i], counts[i])
            t.visibility = if (i == TAB_TITLES || counts[i] > 0) View.VISIBLE else View.GONE
        }
    }

    /** The tab a row belongs to, by its kind */
    private fun tabOf(r: Row) = when (r.kind) { PERSON -> TAB_PEOPLE; COLLECTIONS -> TAB_COLLECTIONS; else -> TAB_TITLES }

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
        rows.startOver()
        rows.rows.clear()
        rows.rows.addAll(next)
        rows.swapIn(before, next, Row::title)
        forget(results)
        list.scrollToPosition(0)
        next.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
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

    /** Each search's number: an older search never draws over a newer one */
    private var searches = 0

    /** The words whose page is on screen */
    private var shownQuery = ""

    /**
     * What the sources asked have answered for these words, every row in its slot and ranked. Until [done] (every
     * source answered or timed out) its titles are only those whose names fit the words.
     */
    private class Page(val query: String, val rows: List<Row>, val done: Boolean = true)

    /** Every row on the page, all tabs */
    private var onPage: List<Row> = emptyList()

    /** A page that came in while the remote was on the results: drawn once the remote leaves them */
    private var waiting: Page? = null

    /** The genres are known (the add-ons' genre lists read): a search reads them, so it waits for them */
    private val genresReady = kotlinx.coroutines.CompletableDeferred<Unit>()

    /**
     * Searches the words: every source is asked at once, each against its own deadline, and no source waits for
     * another: the titles whose names fit the words show as each answers, the rest once all have. The same words ask
     * nothing again while the app runs: their page comes back as it was.
     */
    private suspend fun search(text: String) {
        val q = text.trim()
        val gen = ++searches
        if (q.length < 2) {
            commit(Page(q, emptyList()))
            if (!pick) { last = null; prefs.edit().remove("last_search").apply() }
            return
        }
        val key = pageKey(q)
        var page = pages[key]
        if (page != null) Timber.tag("Marquee").i("search \"$q\": shown from the page kept since it was last searched")
        if (page == null) {
            count.text = "Searching…"
            val got = gather(q) { part -> if (gen == searches) commit(part) }
            if (gen != searches) return
            // kept as the page shows it: cards that came early stay where they were drawn
            page = Page(q, placed(got))
            pages[key] = page
            while (pages.size > PAGES_KEPT) pages.remove(pages.keys.first())
        }
        if (gen != searches) return
        commit(page)
        if (!pick) { last = page; prefs.edit().putString("last_search", q).apply() }
    }

    /**
     * Asks every source and gives [show] the page each time one answers: rows of titles (the genre named, then each
     * kind), then people and collections. The first page waits, at most [FIRST_WAIT_MS], for every kind of title to
     * have answered, so the rows come in their usual order. Returns the whole page.
     */
    private suspend fun gather(q: String, show: (Page) -> Unit): Page = coroutineScope {
        genresReady.await()
        // Modern: films and shows only (live TV channels are not searched here)
        val catalogs = Session.ensureAddons().flatMap { it.searchCatalogs() }.filter { !matinee || it.type == "movie" || it.type == "series" }
        val extra = "search=" + URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val types = catalogs.map { it.type }.distinct().sortedBy { TYPE_ORDER.indexOf(it).takeIf { i -> i >= 0 } ?: TYPE_ORDER.size }
        // words that name a genre ("game show"): what the add-ons list under it
        val genre = if (pick) null else genreOf(q)
        // each source's answer, null while it is out
        val got = MutableList<List<Item>?>(catalogs.size) { null }
        var genreItems: List<Item>? = if (genre == null) emptyList() else null
        var people: List<Row> = emptyList()
        var collections: List<Item> = emptyList()
        // the titles' languages from TMDB, for taste ranking only (add-ons send none); asked alongside the add-ons
        val langs = if (Taste.now == null) null else async { withTimeoutOrNull(DEADLINE_MS) { Tmdb.languagesFor(q) }.orEmpty() }
        var lang: Map<String, String> = emptyMap()
        // why: not a step of its own: it only lets the first page go before every title kind is in
        var open = false
        fun page(done: Boolean): Page {
            val n = norm(q)
            val rows = buildList {
                genre?.let { g -> genreItems?.takeIf { it.isNotEmpty() }?.let { add(Row(g, it, kind = GENRE)) } }
                // one row per kind of title; each row's add-ons in their installed order, each title once
                for (type in types) {
                    var items = catalogs.indices.filter { catalogs[it].type == type }.flatMap { got[it].orEmpty() }.distinctBy { it.id }
                    // names that don't fit wait for every source of this row, and then follow the ones that do
                    if (catalogs.indices.any { catalogs[it].type == type && got[it] == null }) items = items.filter { matchOf(it, n) < NO_MATCH }
                    if (lang.isNotEmpty()) items = items.map { if (it.lang.isNotEmpty()) it else it.copy(lang = lang[Tmdb.langKey(it.name, it.year)].orEmpty()) }
                    if (items.isNotEmpty()) add(Row(typeName(type), byMatch(items, q)))
                }
                addAll(people)
                if (collections.isNotEmpty()) add(Row("Collections", collections, wide = true, kind = COLLECTIONS))
            }
            return Page(q, rows, done)
        }
        fun arrived() {
            if (!open && types.all { t -> catalogs.indices.any { catalogs[it].type == t && got[it] != null } } && genreItems != null) open = true
            if (open) page(false).takeIf { it.rows.isNotEmpty() }?.let(show)
        }
        val sources = mutableListOf<Job>()
        // the log's account of a search, one line a source: what it was, how long it took, what it gave (no addresses)
        val began = SystemClock.elapsedRealtime()
        fun took(source: String, gave: Int?, failed: Boolean = false) = Timber.tag("Marquee").i(
            "search \"$q\": $source ${gave?.let { "gave $it" } ?: if (failed) "failed" else "timed out"} in ${SystemClock.elapsedRealtime() - began} ms")
        catalogs.forEachIndexed { i, c ->
            sources += launch {
                // why: only words for the log line, not a step the search takes
                var failed = false
                val answer = withTimeoutOrNull(DEADLINE_MS) {
                    try {
                        Api.read(c.addon.url("catalog", c.type, c.id, extra)) { j -> j.optJSONArray("metas").objects()
                            .map(Item::from).filter { it.id.isNotEmpty() }
                            .map { if (it.type.isEmpty()) it.copy(type = c.type) else it } }
                    } catch (err: Exception) { LogFile.failed("SearchActivity.gather", err); failed = true; null } // why: no answer leaves this add-on out; the page shows what the others found
                }
                took("${c.addon.name} ${c.type}/${c.id}", answer?.size, failed)
                val items = answer.orEmpty()
                // the taste's languages, waited on only briefly so an add-on's titles never wait long for them
                langs?.let { l -> withTimeoutOrNull(LANG_WAIT_MS) { l.await() }?.let { lang = it } }
                got[i] = items
                arrived()
            }
        }
        if (genre != null) sources += launch {
            val answer = withTimeoutOrNull(DEADLINE_MS) { genreTitles(genre) }
            took("genre $genre", answer?.size)
            genreItems = answer.orEmpty(); arrived()
        }
        // movie collections ("thor" finds the Thor Collection), and people ("vidya balan" finds her work)
        if (!pick) sources += launch {
            val answer = withTimeoutOrNull(DEADLINE_MS) { Collections.search(q) }
            took("collections", answer?.size)
            collections = answer.orEmpty(); arrived()
        }
        if (!pick && q.length >= PEOPLE_MIN) sources += launch {
            val answer = withTimeoutOrNull(DEADLINE_MS) { Tmdb.people(q) }
            took("people", answer?.rows?.sumOf { it.items.size })
            people = answer?.rows.orEmpty().filter { it.items.isNotEmpty() }; arrived()
        }
        // why: a time-out, not an order: one slow kind holds the others back no longer than this
        val wait = launch { kotlinx.coroutines.delay(FIRST_WAIT_MS); open = true; arrived() }
        sources.joinAll()
        wait.cancel()
        page(true).also { p ->
            // each row's titles counted by the add-on catalog that gave them first
            val from = HashMap<String, String>()
            catalogs.forEachIndexed { i, c -> got[i].orEmpty().forEach { from.getOrPut(it.id) { "${c.addon.name} ${c.type}/${c.id}" } } }
            Timber.tag("Marquee").i("search \"$q\": " + p.rows.joinToString { r ->
                val by = r.items.mapNotNull { from[it.id] }.groupingBy { it }.eachCount()
                "${r.title}:${r.items.size}" + if (by.isEmpty()) "" else by.entries.joinToString(prefix = " (", postfix = ")") { "${it.key}: ${it.value}" }
            })
        }
    }

    /** The page's words as the cache knows them: the same words, however typed, are one page */
    private fun pageKey(q: String) = "$pick $matinee ${norm(q)}"

    /**
     * The rows [p] makes of the page. A later page of the same words only adds: every card drawn keeps its place and
     * the new ones follow it. New words are ranked afresh, and the cards already on screen that still fit them follow.
     */
    private fun placed(p: Page): List<Row> {
        val same = p.query == shownQuery
        val old = onPage.associateBy { it.title }
        val rows = p.rows.map { r ->
            val was = old[r.title]?.items ?: return@map r
            val first = if (same) was else r.items
            val then = if (same) r.items else was
            val ids = first.mapTo(HashSet()) { it.id }
            r.copy(items = first + then.filter { it.id !in ids })
        }
        // a row whose sources haven't answered for the new words yet keeps what still fits them
        val kept = if (p.query.length < 2) emptyList() else onPage.filter { o -> p.rows.none { it.title == o.title } }
        if (!list.hasFocus()) return inOrder(rows + kept)
        // the remote is on the results: rows drawn keep their place, new ones come below
        val drawn = onPage.map { it.title }
        return (rows + kept).sortedWith(compareBy<Row> { slot(it) }.thenBy { drawn.indexOf(it.title).takeIf { i -> i >= 0 } ?: drawn.size })
    }

    /** The page's one row order, however late a row's answer came: a genre named, movies, shows, people, collections */
    private fun inOrder(all: List<Row>) = all.sortedWith(compareBy<Row> { slot(it) }.thenBy { r ->
        if (r.kind == GENRE) -1 else TYPE_ORDER.indexOf(r.items.firstOrNull()?.type).takeIf { it >= 0 } ?: TYPE_ORDER.size
    })

    /** Titles first, then people's work, then collections */
    private fun slot(r: Row) = when (r.kind) { PERSON -> 1; COLLECTIONS -> 2; else -> 0 }

    /**
     * The words changed: at once, only the titles and collections whose names fit them stay. A genre's or a person's
     * rows were answers to the old words, so they go.
     */
    private fun narrow(q: String) {
        if (onPage.isEmpty()) return
        val n = norm(q)
        val next = onPage.filter { it.kind != PERSON && it.kind != GENRE }
            .map { r -> r.copy(items = r.items.filter { matchOf(it, n) < NO_MATCH }) }.filter { it.items.isNotEmpty() }
        // no longer any words' whole answer: typing them again asks again
        shownQuery = ""
        waiting = null
        draw(next, fresh = false)
        count.text = ""
    }

    /**
     * The page on screen becomes [p]'s rows. While the remote is on the results only rows and cards added after the
     * ones drawn go in; anything else waits until the remote leaves them.
     */
    private fun commit(p: Page) {
        val next = placed(p)
        if (list.hasFocus() && !onlyAdds(next)) { waiting = p; return }
        waiting = null
        // new words: every row starts at its first card
        val fresh = p.query != shownQuery
        shownQuery = p.query
        draw(next, fresh)
        val found = next.flatMap { it.items }.distinctBy { it.id }.size
        count.text = when {
            p.query.length < 2 -> ""
            !p.done -> "Searching…"
            found == 0 -> "Nothing found for “${p.query}”"
            // Modern: the tabs carry the counts
            matinee -> ""
            else -> "$found ${if (found == 1) "result" else "results"}"
        }
        // row checks (debug builds): the rows as they stand, below the fold too
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) Timber.tag("MarqueeRows").i("search \"${p.query}\" rows: ${rows.rows.joinToString(" | ") { it.title }}")
        suggest()
        if (goWhenIn && rows.rows.isNotEmpty()) { goWhenIn = false; goToResults() }
    }

    /** Whether [next] leaves every row and card drawn (in the tab shown) where it is */
    private fun onlyAdds(next: List<Row>): Boolean {
        // why: only the Modern page draws one tab at a time, so only its drawn rows are compared
        val view = if (matinee) next.filter { tabOf(it) == tab } else next
        return view.size >= rows.rows.size && rows.rows.withIndex().all { (i, r) ->
            view[i].title == r.title && view[i].items.take(r.items.size).map { it.id } == r.items.map { it.id }
        }
    }

    private fun draw(all: List<Row>, fresh: Boolean) {
        onPage = all
        val next = shownRows(all)
        val before = rows.rows.toList()
        if (fresh) rows.startOver()
        rows.rows.clear()
        rows.rows.addAll(next)
        rows.swapIn(before, next, Row::title)
        if (fresh) forget(results)
        // a row put in above the first one is brought into view
        if (fresh || (!list.hasFocus() && before.firstOrNull()?.title != next.firstOrNull()?.title)) list.scrollToPosition(0)
        // the hero follows the remote while it is on the results, else the first card
        if (!list.hasFocus()) next.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) } ?: hero.clear()
    }

    /** The title you typed exactly ("venom the last dance" = "Venom: The Last Dance") comes first; the rest keep the add-on's order */
    private fun norm(s: String) = s.lowercase().replace(NON_WORD, " ").trim()

    /** How close a name is to the words [n]: 0 the exact title, 1 starts with them, 2 a word starts with them, else [NO_MATCH] */
    private fun matchOf(item: Item, n: String): Int {
        val name = norm(item.name)
        return when {
            name == n || norm("${item.name} ${item.year}") == n -> 0
            name.startsWith(n) -> 1
            " $name".contains(" $n") -> 2
            else -> NO_MATCH
        }
    }

    /**
     * A row's cards by how well the name matches the words ([matchOf]). Inside a group the titles that fit the profile's
     * taste (Trakt: its languages and genres) come first; with no taste each group keeps the add-ons' order. The same
     * words always give the same order.
     */
    private fun byMatch(items: List<Item>, q: String): List<Item> {
        val n = norm(q)
        val taste = Taste.now
        // each title's group and score worked out once (a sort asks for them on every comparison)
        return items.map { Triple(it, matchOf(it, n), Taste.score(it, taste)) }
            .sortedWith(compareBy<Triple<Item, Int, Double>> { it.second }.thenByDescending { it.third }).map { it.first }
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
        /** [matchOf] of a name that doesn't fit the words */
        private const val NO_MATCH = 3
        /** The first page of a search waits this long at most for a kind of title no source has answered yet (ms) */
        private const val FIRST_WAIT_MS = 1_500L
        /** Every source of a search answers within this, or is left out of the page (ms) */
        private const val DEADLINE_MS = 12_000L
        /** How long past an add-on's answer its titles wait for their languages (taste ranking), at most */
        private const val LANG_WAIT_MS = 400L
        /** The letters typed before people are looked for */
        private const val PEOPLE_MIN = 3
        /** The kinds of title in their row order; any other kind follows, in the add-ons' order */
        private val TYPE_ORDER = listOf("movie", "series")
        /** Row kinds: a person's work (Tmdb.personRows), collections */
        private const val PERSON = "person"
        private const val COLLECTIONS = "collections"
        /** The pages of the words searched while the app runs, the newest last */
        private val pages = LinkedHashMap<String, Page>()
        private const val PAGES_KEPT = 30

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

        /** The last search's page, while the app runs: Search opens showing it */
        private var last: Page? = null
    }
}
