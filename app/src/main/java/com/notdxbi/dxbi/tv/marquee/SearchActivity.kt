package com.notdxbi.dxbi.tv.marquee

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder

/** Search every add-on that can search, as you type */
class SearchActivity : AppCompatActivity() {
    private val rows = RowsAdapter({ band.view.visibility = android.view.View.VISIBLE; band.show(it) }, { remember(box.text.toString()); Session.open(this, it) })
    private lateinit var recent: LinearLayout
    /** The result the remote rests on: plot, genres and cast (shown once the remote reaches the results) */
    private lateinit var band: DetailsBand
    private lateinit var recentBox: LinearLayout
    private var job: Job? = null
    private lateinit var box: EditText
    private lateinit var status: TextView
    private lateinit var list: RecyclerView
    private val collectionsFirst by lazy { intent.getBooleanExtra("collections", false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(40), dp(28), 0, 0)
            // results scroll under the search box, never over it
            clipChildren = true
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(iconButton(R.drawable.ic_mq_back, "Back").apply { setOnClickListener { finish() } }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) })
        box = EditText(this).apply {
            hint = if (collectionsFirst) "Search collections, movies and shows" else "Search movies, shows, actors and collections"
            setHintTextColor(Ui.MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = round(Ui.SURFACE_2, 8, this@SearchActivity)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_mq_search, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            compoundDrawableTintList = ColorStateList.valueOf(Ui.MUTED)
        }
        top.addView(box, LinearLayout.LayoutParams(dp(520), LinearLayout.LayoutParams.WRAP_CONTENT))
        // say it instead of typing it: the TV's own voice search (Bikram, 2026-11-27)
        top.addView(iconButton(R.drawable.ic_mq_mic, "Voice search").apply { setOnClickListener { listen() } },
            LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(12) })
        root.addView(top)
        status = label("", 14f, Ui.MUTED).apply { setPadding(dp(4), dp(14), 0, dp(6)) }
        root.addView(status)
        // recent searches, kept on this TV only: shown while the box is empty
        recentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(10), 0, 0) }
        recentBox.addView(label("Recent searches", 14f, Ui.MUTED, bold = true))
        recent = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; setPadding(dp(4), dp(10), dp(40), dp(10)) }
        recentBox.addView(hScroll(this, recent))
        recentBox.addView(label("Long-press a search to remove it", 11f, Ui.MUTED).apply { setPadding(dp(4), dp(2), 0, 0) })
        root.addView(recentBox)
        band = DetailsBand(this, "")
        band.view.visibility = android.view.View.GONE
        root.addView(band.view)
        list = scrollList(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = rows
            itemAnimator = null
            setPadding(0, dp(10), 0, dp(200))
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                job?.cancel()
                job = lifecycleScope.launch { delay(600); search(s?.toString().orEmpty()) }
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
        showRecent()
        box.requestFocus()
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
        val ask = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a movie, show or actor")
        try { voice.launch(ask) }
        catch (_: android.content.ActivityNotFoundException) { android.widget.Toast.makeText(this, "This TV has no voice search", android.widget.Toast.LENGTH_SHORT).show() }
    }

    // ---- Search history ----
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
        val past = history()
        recent.removeAllViews()
        recentBox.visibility = if (past.isEmpty() || box.text.trim().length >= 2) android.view.View.GONE else android.view.View.VISIBLE
        if (recentBox.visibility == android.view.View.VISIBLE) band.view.visibility = android.view.View.GONE
        for (q in past) {
            recent.addView(chip(q).apply {
                setOnClickListener { box.setText(q); box.setSelection(q.length); remember(q); job?.cancel(); job = lifecycleScope.launch { search(q); goToResults() } }
                setOnLongClickListener { saveHistory(history().filterNot { it == q }); showRecent(); recent.getChildAt(0)?.requestFocus() ?: box.requestFocus(); true }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) })
        }
        if (past.isNotEmpty()) recent.addView(chip("Clear history").apply {
            setOnClickListener { saveHistory(emptyList()); showRecent(); box.requestFocus() }
        })
    }

    private suspend fun search(text: String) {
        val q = text.trim()
        // the last answer stays on screen while the new one comes in, row by row, in place
        val stale = rows.rows.toList()
        val fresh = mutableListOf<Row>()
        fun show(done: Boolean) {
            val next = fresh + if (done) emptyList() else stale.filter { o -> fresh.none { it.title == o.title } }
            val before = rows.rows.toList()
            rows.rows.clear()
            rows.rows.addAll(next)
            rows.swapIn(before, next, { a, b -> a.title == b.title }, { a, b -> a.items.map { it.id } == b.items.map { it.id } })
        }
        showRecent()
        if (q.length < 2) { status.text = ""; show(true); return }
        val catalogs = Session.ensureAddons().flatMap { it.searchCatalogs() }
        status.text = "Searching…"
        val extra = "search=" + URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val coroutineScope = lifecycleScope
        // movie collections too ("thor" finds the Thor Collection); first when you came from Collections
        val collections = coroutineScope.async { withTimeoutOrNull(15_000) { Collections.search(q) }.orEmpty() }
        // actors too ("varun" finds Varun Dhawan and Varun Sharma): a row of each one's films and shows
        val people = coroutineScope.async { withTimeoutOrNull(30_000) { Tmdb.people(q) }.orEmpty() }
        var found = 0
        fun addCollections(items: List<Item>) {
            if (items.isEmpty()) return
            fresh.add(Row("Collections", items, wide = true, kind = "collections"))
            show(false)
            found += items.size
        }
        if (collectionsFirst) addCollections(collections.await())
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
            var title = typeName(c.type)
            if (fresh.any { it.title == title }) title = "$title · ${c.addon.name}"
            fresh.add(Row(title, items))
            show(false)
            found += items.size
        }
        if (!collectionsFirst) addCollections(collections.await())
        for (r in people.await()) { fresh.add(r); show(false); found += r.items.size }
        show(true)
        status.text = if (found == 0) "Nothing found for “$q”" else ""
    }

    /** The title you typed exactly ("venom the last dance" = "Venom: The Last Dance") comes first; the rest keep the add-on's order */
    private fun exactFirst(items: List<Item>, q: String): List<Item> {
        fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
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
        list.postDelayed({
            val boxRow = list.layoutManager?.findViewByPosition(0) as? ViewGroup ?: return@postDelayed
            val inner = (0 until boxRow.childCount).map { boxRow.getChildAt(it) }.firstOrNull { it is RecyclerView } as? RecyclerView
            inner?.getChildAt(0)?.requestFocus()
        }, 150)
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }
}
