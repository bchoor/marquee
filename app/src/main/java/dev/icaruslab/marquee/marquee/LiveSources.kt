package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import timber.log.Timber

/**
 * The quiet checks of a live stream's other sources and the "Better source found" offer, for any live stream:
 * a Live TV channel's copies (LiveOverlay) or a live event's sources from its page (PlayerActivity, through Play)
 * (Bikram, 2026-12-06: "we are checking multiple sources for those as well"). Like tasting each pot one spoon at a
 * time while the meal on the table goes fine: after 20 s without a stall, one source at a time (LiveProbe); a stall
 * stops a running check; once all are done, a clearly better one is offered once, for 10 s.
 */
class LiveSources(private val act: Activity, parent: FrameLayout, private val host: Host) {
    interface Host {
        /** How long it has played without a stall, in ms */
        fun smoothMs(): Long
        /** Smooth play before checks start: Live TV 20 s; a sports game checks the others as soon as one is tuned (Bikram, 2026-12-07) */
        fun waitMs(): Long = 20_000
        /** A panel is open: no "Better source found" until it closes (it couldn't take OK there) */
        fun quiet(): Boolean = false
        /** The playing source as the player has it */
        fun now(): LiveOverlay.Now
        /** Every source's address, in the order shown (Source 1 first); empty: nothing to check */
        fun urls(): List<String>
        /** Picture heights the list itself gives (0: not known), for the playing one when the player has none */
        fun heights(): List<Int> = emptyList()
        /** The source playing now */
        fun current(): Int
        /** The offer was taken: play source [i] */
        fun switchTo(i: Int)
        /** A check finished: redraw what shows the results */
        fun changed() {}
    }

    private val handler = Handler(Looper.getMainLooper())
    private val checks = HashMap<Int, LiveProbe.Result>()
    private var decided = false
    private var offerIdx = -1
    private var gen = 0
    private val offerBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; background = round(Ui.SHEET_PANEL, 14, act); setPadding(act.dp(24), act.dp(18), act.dp(24), act.dp(18)); visibility = View.GONE }

    init {
        parent.addView(offerBox, FrameLayout.LayoutParams(act.dp(420), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, act.dp(36), act.dp(40), 0) })
    }

    /** "Better source found" is on screen */
    val offering get() = offerIdx >= 0

    fun start() {
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1_000)
    }

    /** No more checks (the player is closing) */
    fun release() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(offerGone)
        LiveProbe.cancel("left live")
    }

    /** A new stream or source: its checks start over (results already known are kept by LiveProbe) */
    fun newSource() {
        gen++
        checks.clear()
        decided = false
        LiveProbe.cancel("new source")
        if (offerIdx >= 0) hideOffer("closed for a new source")
    }

    /** Source [i] was checked in the last 5 min and didn't answer: a failover skips it */
    fun bad(i: Int) = host.urls().getOrNull(i)?.let { LiveProbe.bad(it) } == true

    /** Source [i]'s check this play, or one LiveProbe still holds */
    fun result(i: Int): LiveProbe.Result? = checks[i] ?: host.urls().getOrNull(i)?.let { LiveProbe.known(it) }

    /** Source [i] in a list: Source 2 · 1080p · English · 2.4×, or "checking…" until its check is done */
    fun line(i: Int, playingHere: Boolean = true): String {
        val u = host.urls().getOrNull(i) ?: return "Source ${i + 1}"
        val head = "Source ${i + 1}"
        if (playingHere && i == host.current()) {
            val now = host.now()
            val h = now.height ?: host.heights().getOrNull(i) ?: 0
            return listOf(head, if (h > 0) "${h}p" else "", LiveProbe.langName(lang(now.lang)), now.delivery?.let { x(it) } ?: "").filter { it.isNotEmpty() }.joinToString(" · ")
        }
        val r = (if (playingHere) checks[i] else null) ?: LiveProbe.known(u)
        return when {
            r == null && LiveProbe.refuses(u) -> "$head · not checked (host allows one stream)"
            r == null -> "$head · checking…"
            r.error != null -> "$head · no answer"
            else -> listOf(head, r.res, LiveProbe.langName(r.lang), r.delivery?.let { x(it) } ?: "").filter { it.isNotEmpty() }.joinToString(" · ")
        }
    }

    /** A result's details for a card elsewhere (the title page's Sources): 1080p · English · 2.4× (empty: not checked) */
    fun details(url: String): String = LiveProbe.summary(url)

    /** OK while the offer shows: switch */
    fun accept() {
        val i = offerIdx
        hideOffer("taken, switching to source ${i + 1}")
        if (i in host.urls().indices) host.switchTo(i)
    }

    /** Back while the offer shows: stay */
    fun stay() = hideOffer("stays on source ${host.current() + 1}")

    private fun x(d: Float) = "%.1f×".format(java.util.Locale.US, d)
    private fun lang(l: String?) = l?.takeUnless { it.isEmpty() || it == "und" }

    /** A source asked to be checked again (hold OK on it): it goes before the others */
    private var wanted = -1
    fun recheck(i: Int) { host.urls().getOrNull(i)?.let { LiveProbe.forget(it) }; checks.remove(i); decided = false; wanted = i; host.changed() }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 1_000)
            val urls = host.urls()
            if (urls.size < 2) return
            val smooth = host.smoothMs()
            if (LiveProbe.busy) { if (smooth == 0L && host.waitMs() > 0) LiveProbe.cancel("stall"); return }
            if (smooth < host.waitMs()) return
            val cur = host.current()
            val next = wanted.takeIf { it in urls.indices && it != cur && it !in checks }.also { wanted = -1 } ?: urls.indices.firstOrNull { it != cur && it !in checks && LiveProbe.known(urls[it]) == null && !LiveProbe.bad(urls[it]) && !LiveProbe.refuses(urls[it]) }
            if (next == null) { if (!decided && !host.quiet()) { decided = true; offer(urls, cur) }; return }
            val my = gen
            val label = "source ${next + 1} of ${urls.size}"
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe $label starts after ${smooth / 1000} s smooth")
            LiveProbe.start(urls[next], label) { r ->
                if (my != gen) return@start
                checks[next] = r
                // a source that didn't answer is only skipped for now: checked again 5 min later (Bikram, 2026-12-07: no bans)
                if (r.error != null) handler.postDelayed({ if (my == gen) { checks.remove(next); decided = false } }, LiveProbe.badMs())
                host.changed()
            }
        }
    }

    /**
     * Offers a source only when it is clearly better (Bikram, 2026-12-06: "better connection quality, better resolution,
     * then we ask"; "there's also language"): a bigger picture delivered at 1.5× real time or more, or, at the same
     * picture, the sound in the app's audio language when the playing one isn't.
     */
    private fun offer(urls: List<String>, cur: Int) {
        val now = host.now()
        val nowH = now.height ?: host.heights().getOrNull(cur) ?: 0
        val nowLang = lang(now.lang)
        val pref = Prefs.audioLanguage
        val prefOk = pref != null && LiveProbe.sameLang(nowLang, pref)
        val good = urls.indices.filter { it != cur }.mapNotNull { i ->
            (checks[i] ?: LiveProbe.known(urls[i]))?.takeIf { it.error == null && (it.delivery ?: 0f) >= 1.5f }?.let { i to it }
        }
        // a bigger picture, unless it would take away the sound in the app's language
        val bigger = good.filter { (_, r) -> r.height > nowH && (pref == null || lang(r.lang) == null || LiveProbe.sameLang(r.lang, pref)) }
            .maxWithOrNull(compareBy<Pair<Int, LiveProbe.Result>>({ it.second.height }, { if (LiveProbe.sameLang(it.second.lang, pref)) 1 else 0 }, { it.second.delivery ?: 0f }))
        val speech = if (bigger == null && pref != null && !prefOk) good.filter { (_, r) -> r.height >= nowH && LiveProbe.sameLang(r.lang, pref) }.maxByOrNull { it.second.delivery ?: 0f } else null
        val nowText = listOf(if (nowH > 0) "${nowH}p" else "?", LiveProbe.langName(nowLang).ifEmpty { "?" }, now.delivery?.let { x(it) } ?: "?").joinToString(" · ")
        val pick = bigger ?: speech
        if (pick == null) {
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe none better (now $nowText, ${good.size} of ${urls.size - 1} others at 1.5× or more)")
            return
        }
        val (i, r) = pick
        val title = listOf("Source ${i + 1}", r.res, LiveProbe.langName(r.lang)).filter { it.isNotEmpty() }.joinToString(" · ")
        val why = if (pick === bigger) "bigger picture (${r.res} vs ${if (nowH > 0) "${nowH}p" else "?"}), ${x(r.delivery ?: 0f)} real time"
            else "${LiveProbe.langName(r.lang)} sound, ${x(r.delivery ?: 0f)} real time"
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe offer source ${i + 1}: $title · ${x(r.delivery ?: 0f)} (now source ${cur + 1}: $nowText)")
        offerIdx = i
        offerBox.removeAllViews()
        offerBox.addView(act.label("Better source found", 18f, Ui.TEXT, bold = true))
        offerBox.addView(act.label(title, 16f, Ui.PEACH, bold = true).apply { setPadding(0, act.dp(8), 0, 0) })
        offerBox.addView(act.label(why, 13f, Ui.MUTED, lines = 2).apply { setPadding(0, act.dp(4), 0, 0) })
        val keys = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, act.dp(14), 0, 0) }
        keys.addView(act.label("OK  Switch", 14f, Ui.BG, bold = true).apply { background = round(Color.WHITE, 6, act); setPadding(act.dp(12), act.dp(6), act.dp(12), act.dp(6)) })
        keys.addView(act.label("Back  Stay", 14f, Ui.MUTED).apply { setPadding(act.dp(18), 0, 0, 0) })
        offerBox.addView(keys)
        offerBox.visibility = View.VISIBLE
        offerBox.bringToFront()
        handler.removeCallbacks(offerGone)
        handler.postDelayed(offerGone, 10_000)
    }

    /** A panel opened over the offer: it goes, and is made again once the panel closes */
    fun drop() { if (offerIdx >= 0) { hideOffer("a panel opened"); decided = false } }

    private val offerGone = Runnable { hideOffer("expired, stays on source ${host.current() + 1}") }

    private fun hideOffer(why: String) {
        if (offerIdx < 0) return
        offerIdx = -1
        handler.removeCallbacks(offerGone)
        offerBox.visibility = View.GONE
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe offer $why")
    }
}
