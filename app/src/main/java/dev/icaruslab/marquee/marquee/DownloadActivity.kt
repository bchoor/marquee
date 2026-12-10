package dev.icaruslab.marquee.marquee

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
import timber.log.Timber

/**
 * In the player's place while a download extension fetches a "download first" source (Bikram, 2026-12-04): its progress,
 * read every 5 s from the server's /downloads, and the film starts by itself when it is ready. Cancel (or Back) only
 * closes this screen: the download goes on, the Sources card says DOWNLOADING 42%, and picking it again comes back here.
 */
class DownloadActivity : AppCompatActivity() {
    private lateinit var heading: android.widget.TextView
    private lateinit var swarm: android.widget.TextView
    private lateinit var bar: ProgressBar
    private lateinit var percent: android.widget.TextView
    private lateinit var stats: android.widget.TextView
    private var done = false
    private lateinit var source: Source
    private var hash = ""
    /** The server has listed it at least once while this screen was up */
    private var listed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = Downloads.waiting
        val h = s?.let { Downloads.keyOf(it) }
        if (s == null || h == null) { finish(); return }
        source = s
        hash = h
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val wrap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        fun below(dp: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(dp) }
        col.addView(label(listOf(Downloads.waitingTitle, listOf(source.resLabel, source.pictureLabel).filter { it.isNotEmpty() }.joinToString(" ")).filter { it.isNotEmpty() }.joinToString(" · "), 22f, bold = true).apply { gravity = Gravity.CENTER }, wrap)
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
        // the live count (Bikram, 2026-12-05: "show it on screen. Number of seeds and peers")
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
        paint(Downloads.status(source))

        // not downloading yet: ask first (Bikram, 2026-12-05: "do you want to download this")
        if (Downloads.status(source) == null) {
            val seeds = source.seeds?.let { " · 👤 $it" }.orEmpty()
            android.app.AlertDialog.Builder(this).setTitle("Download this one?")
                .setMessage("${Downloads.waitingTitle} · ${source.resLabel}$seeds\nIt isn't ready to play yet.")
                .setPositiveButton("Download") { _, _ -> note("confirm: download"); Downloads.markSent(hash); paint(Downloads.status(source)); follow(send = true) }
                .setNegativeButton("Not now") { _, _ -> note("confirm: not now"); leave() }
                .setOnCancelListener { leave() }
                .show()
        } else follow(send = false)
    }

    /** Watches the server's queue every 5 s until it can play; [send] first hands the stream to the extension, which starts the download */
    private fun follow(send: Boolean) {
        lifecycleScope.launch {
            if (send) {
                try { withContext(Dispatchers.IO) { Downloads.send(Downloads.waitingItem, source.json) }; note("sent to the server") }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    // a refusal stays on screen, and the note that it was sent goes
                    note("send failed: ${e.message}")
                    Downloads.forgetSent(hash)
                    heading.text = "Couldn't send it: ${e.message}"
                    bar.isIndeterminate = false; bar.progress = 0; percent.text = ""; stats.text = ""; swarm.text = ""
                    return@launch
                }
            }
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (!done) {
                    val read = try { withContext(Dispatchers.IO) { Downloads.fetch(listOf(hash)) }; true } catch (_: Exception) { false }
                    // the server's word, else this TV's own note that it was sent (an extension can take a while to list it)
                    val st = Downloads.status(source)
                    if (st != null && !st.sent) listed = true
                    if (read && st == null && listed) { gone(); return@repeatOnLifecycle }
                    if (read) paint(st)
                    if (st?.ready == true) { ready(); return@repeatOnLifecycle }
                    delay(5_000)
                }
            }
        }
    }

    private fun paint(st: Downloads.Status?) {
        if (st == null || st.sent) {
            heading.text = if (st == null) "Asking your Marquee server to download this one…" else "Sent · waiting for the download to start…"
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
            st.state == "failed" -> "The download failed"
            st.stuck -> "Nobody is sharing this, so it will be cancelled" + (st.cancelMin?.let { " in $it min" } ?: "")
            st.state == "queued" -> "Waiting in the queue…"
            st.percent == 0 && st.speed == 0L -> "Finding peers…"
            else -> "Downloading this one"
        }
        stats.text = if (st.ready) "" else listOfNotNull(
            if (st.speed > 0) "${mb(st.speed)} MB/s" else null,
            if (st.size > 0) "${gb(st.done)} of ${gb(st.size)} GB" else null,
            if (st.eta in 1 until 7 * 86_400) "~${minutes(st.eta)}" else null,
        ).joinToString("  ·  ")
        swarm.text = if (st.ready || st.peers < 0) "" else "Peers ${st.peers}"
        swarm.setTextColor(if (st.stuck) Ui.DOWN else Ui.MUTED)
        note("shows ${st.percent}% ready=${st.ready} state=${st.state} peers=${st.peers}")
    }

    /** Listed, then gone (the extension cancels a download nobody shares): say so, then close */
    private fun gone() {
        if (done) return
        done = true
        note("gone from the queue: cancelled")
        heading.text = "Cancelled · nobody was sharing it"
        bar.isIndeterminate = false; bar.progress = 0; percent.text = ""; stats.text = ""; swarm.text = ""
        Downloads.onReady = null
        lifecycleScope.launch { delay(2_000); finish() }
    }

    private fun ready() {
        if (done) return
        done = true
        note("ready: playing")
        Downloads.onReady?.invoke(this)
        Downloads.onReady = null
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /** Cancel and Back ask first (Bikram, 2026-12-05): stop it, keep it going, or stay here */
    private fun askCancel() {
        if (done) return
        android.app.AlertDialog.Builder(this).setTitle("Cancel this download?")
            .setPositiveButton("Stop download") { _, _ -> stop() }
            .setNegativeButton("Keep downloading") { _, _ -> leave() }
            .setNeutralButton("Stay", null)
            .show()
    }

    /** Stops it, says so once the server confirms, then closes; a refusal stays on screen ("I can't tell if a cancel actually went through") */
    private fun stop() {
        heading.text = "Cancelling…"
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) { Downloads.cancelStream(hash) }
            if (err == null) {
                done = true
                note("cancel: removed")
                heading.text = "Cancelled · removed"
                bar.progress = 0; percent.text = ""; stats.text = ""; swarm.text = ""
                Downloads.onReady = null
                delay(2_000)
                finish()
            } else {
                note("cancel: failed $err")
                heading.text = "Couldn't cancel: $err"
            }
        }
    }

    /** Keep downloading: this screen closes, the download goes on */
    private fun leave() {
        if (done) return
        done = true
        note("cancel: screen closed, download left running")
        Downloads.onReady = null
        finish()
    }

    private fun mb(b: Long) = "%.0f".format(b / 1_000_000.0)
    private fun gb(b: Long) = if (b >= 10_000_000_000) "%.0f".format(b / 1e9) else "%.1f".format(b / 1e9)
    private fun minutes(s: Long) = if (s < 3600) "${(s + 59) / 60} min" else "${s / 3600} h ${(s % 3600) / 60} min"
    private fun note(text: String) { if (LogFile.debugLogging) Timber.tag("MarqueeDownload").d(text) }
}
