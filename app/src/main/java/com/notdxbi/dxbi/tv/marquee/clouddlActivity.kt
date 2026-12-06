package com.notdxbi.dxbi.tv.marquee

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * In the player's place while clouddl downloads a "download first" source (Bikram, 2026-12-04): its progress, read
 * every 5 s, and the film starts by itself when it is ready. Cancel (or Back) only closes this screen: clouddl keeps
 * downloading, the Sources card says DOWNLOADING 42%, and picking it again comes back here.
 */
class clouddlActivity : AppCompatActivity() {
    private lateinit var heading: android.widget.TextView
    private lateinit var swarm: android.widget.TextView
    private lateinit var bar: ProgressBar
    private lateinit var percent: android.widget.TextView
    private lateinit var stats: android.widget.TextView
    private var done = false
    private lateinit var source: Source
    private var hash = ""
    /** clouddl has listed it at least once while this screen was up */
    private var listed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = clouddl.waiting
        val h = s?.let { clouddl.hashOf(it) }
        if (s == null || h == null) { finish(); return }
        source = s
        hash = h
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val wrap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        fun below(dp: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(dp) }
        col.addView(label(listOf(clouddl.waitingTitle, listOf(source.resLabel, source.pictureLabel).filter { it.isNotEmpty() }.joinToString(" ")).filter { it.isNotEmpty() }.joinToString(" · "), 22f, bold = true).apply { gravity = Gravity.CENTER }, wrap)
        heading = label("", 16f, Ui.MUTED, reserve = true).apply { gravity = Gravity.CENTER }
        col.addView(heading, LinearLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Ui.TRACK_ON_PICTURE)
        }
        line.addView(bar, LinearLayout.LayoutParams(dp(420), dp(10)))
        percent = label("", 16f, bold = true, reserve = true).apply { gravity = Gravity.END }
        line.addView(percent, LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(14) })
        col.addView(line, below(22))
        stats = label("", 14f, Ui.MUTED, reserve = true).apply { gravity = Gravity.CENTER }
        col.addView(stats, LinearLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        // clouddl's live count (Bikram, 2026-12-05: "show it on screen. Number of seeds and peers")
        swarm = label("", 14f, Ui.MUTED, reserve = true).apply { gravity = Gravity.CENTER }
        col.addView(swarm, LinearLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        col.addView(label("Plays by itself when ready", 14f, Ui.MUTED).apply { gravity = Gravity.CENTER }, below(22))
        val cancel = pillButton(null, "Cancel").apply { isFocusable = true; setOnClickListener { askCancel() } }
        col.addView(cancel, below(30))

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        })
        cancel.requestFocus()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = askCancel() })
        paint(clouddl.status(source))

        // not on clouddl yet: ask first (Bikram, 2026-12-05: "do you want clouddl download this")
        if (clouddl.status(source) == null) {
            val seeds = source.seeds?.let { " · 👤 $it" }.orEmpty()
            android.app.AlertDialog.Builder(this).setTitle("Download this with clouddl?")
                .setMessage("${clouddl.waitingTitle} · ${source.resLabel}$seeds\nIt isn't ready to play yet.")
                .setPositiveButton("Download") { _, _ -> note("confirm: download"); clouddl.markSent(hash); paint(clouddl.status(source)); follow(kick = true) }
                .setNegativeButton("Not now") { _, _ -> note("confirm: not now"); leave() }
                .setOnCancelListener { leave() }
                .show()
        } else follow(kick = false)
    }

    /** Watches clouddl every 5 s until it can play; [kick] first opens the add-on's link once, which starts the download */
    private fun follow(kick: Boolean) {
        lifecycleScope.launch {
            if (kick) withContext(Dispatchers.IO) { kick(source.url, source.headers) }
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (!done) {
                    val read = try { withContext(Dispatchers.IO) { clouddl.fetch(listOf(hash)) }; true } catch (_: Exception) { false }
                    // clouddl's word, else this TV's own note that it was sent (clouddl can take a while to list it)
                    val st = clouddl.status(source)
                    if (st != null && !st.sent) listed = true
                    if (read && st == null && listed) { gone(); return@repeatOnLifecycle }
                    if (read) paint(st)
                    if (st?.ready == true) { ready(); return@repeatOnLifecycle }
                    delay(5_000)
                }
            }
        }
    }

    /** One request to the link, not followed and not read: swarmio adds the swarm to clouddl when it is asked */
    private fun kick(url: String, headers: org.json.JSONObject?) {
        try {
            val http = Api.http.newBuilder().followRedirects(false).followSslRedirects(false).readTimeout(20, TimeUnit.SECONDS).build()
            val b = Request.Builder().url(url)
            headers?.keys()?.forEach { k -> b.header(k, headers.optString(k)) }
            http.newCall(b.build()).execute().use { r -> note("asked the add-on: HTTP ${r.code}") }
        } catch (e: Exception) { note("asked the add-on: ${e.javaClass.simpleName}") }
    }

    private fun paint(st: clouddl.Status?) {
        if (st == null || st.sent) {
            heading.text = if (st == null) "Asking clouddl to download this one…" else "Sent to clouddl · waiting for clouddl to pick it up…"
            bar.isIndeterminate = true
            percent.text = ""
            stats.text = ""
            swarm.text = ""
            return
        }
        bar.isIndeterminate = false
        bar.progress = st.percent
        percent.text = "${st.percent}%"
        heading.text = when {
            st.ready -> "Ready, starting…"
            st.noSeeds -> "No seeds found, so clouddl will cancel this" + (st.cancelMin?.let { " in $it min" } ?: "")
            st.percent == 0 && st.speed == 0L -> "clouddl is finding peers…"
            else -> "clouddl is downloading this one"
        }
        stats.text = if (st.ready) "" else listOfNotNull(
            if (st.speed > 0) "${mb(st.speed)} MB/s" else null,
            if (st.size > 0) "${gb(st.done)} of ${gb(st.size)} GB" else null,
            if (st.eta in 1 until 7 * 86_400) "~${minutes(st.eta)}" else null,
        ).joinToString("  ·  ")
        swarm.text = if (st.ready || st.seeds < 0) "" else "Seeds ${st.seeds}  ·  Peers ${st.peers.coerceAtLeast(0)}"
        swarm.setTextColor(if (st.seeds == 0) Ui.DOWN else Ui.MUTED)
        note("shows ${st.percent}% ready=${st.ready} seeds=${st.seeds} peers=${st.peers}")
    }

    /** clouddl listed it, then stopped (the server cancels a swarm without seeds): say so, then close */
    private fun gone() {
        if (done) return
        done = true
        note("gone from clouddl: cancelled")
        heading.text = "Cancelled · no seeds found"
        bar.isIndeterminate = false; bar.progress = 0; percent.text = ""; stats.text = ""; swarm.text = ""
        clouddl.onReady = null
        lifecycleScope.launch { delay(2_000); finish() }
    }

    private fun ready() {
        if (done) return
        done = true
        note("ready: playing")
        clouddl.onReady?.invoke(this)
        clouddl.onReady = null
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /** Cancel and Back ask first (Bikram, 2026-12-05): stop it on clouddl, keep it going, or stay here */
    private fun askCancel() {
        if (done) return
        android.app.AlertDialog.Builder(this).setTitle("Cancel this download?")
            .setPositiveButton("Stop download") { _, _ -> stop() }
            .setNegativeButton("Keep downloading") { _, _ -> leave() }
            .setNeutralButton("Stay", null)
            .show()
    }

    /** Deletes it on clouddl, says so once clouddl confirms, then closes; a refusal stays on screen ("I can't tell if a cancel actually went through") */
    private fun stop() {
        heading.text = "Cancelling…"
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) { clouddl.cancel(hash) }
            if (err == null) {
                done = true
                note("cancel: removed from clouddl")
                heading.text = "Cancelled · removed from clouddl"
                bar.progress = 0; percent.text = ""; stats.text = ""; swarm.text = ""
                clouddl.onReady = null
                delay(2_000)
                finish()
            } else {
                note("cancel: failed $err")
                heading.text = "Couldn't cancel: $err"
            }
        }
    }

    /** Keep downloading: this screen closes, clouddl keeps downloading */
    private fun leave() {
        if (done) return
        done = true
        note("cancel: screen closed, download left running")
        clouddl.onReady = null
        finish()
    }

    private fun mb(b: Long) = "%.0f".format(b / 1_000_000.0)
    private fun gb(b: Long) = if (b >= 10_000_000_000) "%.0f".format(b / 1e9) else "%.1f".format(b / 1e9)
    private fun minutes(s: Long) = if (s < 3600) "${(s + 59) / 60} min" else "${s / 3600} h ${(s % 3600) / 60} min"
    private fun note(text: String) { if (LogFile.debugLogging) Timber.tag("Marqueeclouddl").d(text) }
}
