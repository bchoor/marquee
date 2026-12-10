package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.SharedPreferences

/**
 * Everything the Settings page sets, kept in the "marquee" preferences on the TV.
 * Each choice is stored as the index of its option; the getters turn it into what the code needs.
 */
object Prefs {
    private lateinit var p: SharedPreferences
    fun init(context: Context) {
        p = context.applicationContext.getSharedPreferences("marquee", Context.MODE_PRIVATE)
    }
    val ready get() = ::p.isInitialized

    fun choice(key: String, default: Int) = if (ready) p.getInt(key, default) else default
    fun setChoice(key: String, v: Int) = p.edit().putInt(key, v).apply()
    fun on(key: String, default: Boolean) = if (ready) p.getBoolean(key, default) else default
    fun setOn(key: String, v: Boolean) = p.edit().putBoolean(key, v).apply()
    fun text(key: String) = if (ready) p.getString(key, "").orEmpty() else ""
    /** A setting the server keeps for every TV (the playlist, pins, the add-on order) is passed on to it too (PrefsSync) */
    fun setText(key: String, v: String) { p.edit().putString(key, v).apply(); PrefsSync.setting(key, v) }
    /** Kept on this TV only: the server's own copy taken, or sync bookkeeping */
    fun setTextQuiet(key: String, v: String) { p.edit().putString(key, v).apply(); rankCache = null }
    fun setSetQuiet(key: String, v: Set<String>) = p.edit().putStringSet(key, v).apply()
    fun setOnQuiet(key: String, v: Boolean) = p.edit().putBoolean(key, v).apply()
    /** Written to disk before it returns (off the main thread only): a sign-in kept this way survives the app being killed at once */
    fun setTextNow(key: String, v: String) = p.edit().putString(key, v).commit()
    fun set(key: String): Set<String> = if (ready) p.getStringSet(key, emptySet()).orEmpty() else emptySet()
    fun setSet(key: String, v: Set<String>) = p.edit().putStringSet(key, v).apply()
    private val profileKeys = listOf("thumbs:", "trakt_token:", "trakt_avatar:", "profile_label:")
    /** A profile renamed or removed: every setting kept under ":old" moves to ":new" (new empty: it goes) */
    fun moveProfile(old: String, new: String) { Store.moveProfile(old, new); moveKeys(old, new) }
    private fun moveKeys(old: String, new: String) = p.edit().apply {
        for ((k, v) in p.all.toMap()) if (profileKeys.any { k == it + old }) {
            remove(k)
            if (new.isEmpty()) continue
            val nk = k.removeSuffix(old) + new
            when (v) { is String -> putString(nk, v); is Set<*> -> putStringSet(nk, v.filterIsInstance<String>().toSet()); is Boolean -> putBoolean(nk, v); is Int -> putInt(nk, v); is Long -> putLong(nk, v) }
        }
    }.apply()
    fun has(key: String) = ready && p.contains(key)
    /** The names of the settings that [match] */
    fun keysWhere(match: (String) -> Boolean): Set<String> = if (ready) p.all.keys.filter(match).toSet() else emptySet()
    /** Removes every setting whose name [match]es (a debug test's new-TV reset), written at once: the test may stop the app next */
    fun removeWhere(match: (String) -> Boolean) = p.edit().apply { p.all.keys.filter(match).forEach { remove(it) } }.commit()

    // ---- Playback ----
    val LOAD_AHEAD = listOf(15, 30, 45, 60)
    val MEMORY_CAP = listOf(128, 192, 256)
    val START_AFTER = listOf(2, 5, 10)
    val STOP_AFTER = listOf(0, 2, 3, 5)
    val loadAheadS get() = LOAD_AHEAD[choice("buf_sec", 1).coerceIn(0, 3)]
    val memoryCapMb get() = MEMORY_CAP[choice("buf_mb", 1).coerceIn(0, 2)]
    val startAfterS get() = START_AFTER[choice("buf_start", 0).coerceIn(0, 2)]
    val autoplayNext get() = on("autoplay", true)
    /** Timeline steps for Left/Right (seconds): a press moves the first one on; held, each 1.5 s moves to the next */
    val SCRUB_STEPS = listOf(5, 10, 30, 60, 120)
    val scrubSteps: List<Int> get() = (if (ready && p.contains("scrub_steps")) set("scrub_steps") else setOf("5", "30"))
        .mapNotNull { it.toIntOrNull() }.filter { it in SCRUB_STEPS }.sorted().ifEmpty { listOf(5) }
    fun setScrubStep(seconds: Int, on: Boolean) {
        val now = scrubSteps.toSet().let { if (on) it + seconds else it - seconds }
        if (now.isNotEmpty()) setSet("scrub_steps", now.map { it.toString() }.toSet())
    }
    /** Episodes played on their own in a row before "Still watching?" (0: never asks) */
    val stopAfter get() = STOP_AFTER[choice("still", 2).coerceIn(0, 3)]
    /** 0 always, 1 ask, 2 never */
    val resume get() = choice("resume", 0)

    // ---- Sources ----
    val PER_RES = listOf(3, 5, 10, 0)
    val MAX_4K = listOf(0, 40, 60, 80, 100, 150, 200)
    val MAX_1080 = listOf(0, 10, 20, 30)
    /** "All", "4K" or "1080p": where the Filter button starts */
    val defaultRes get() = listOf("All", "4K", "1080p")[choice("src_res", 0).coerceIn(0, 2)]
    val defaultMust: Set<String> get() = if (ready && p.contains("src_must")) set("src_must") else setOf("Instant")
    val perRes get() = PER_RES[choice("src_per_res", 1).coerceIn(0, 3)]
    /** a new key, so every TV starts on 200 GB (Bikram: 100 GB is too low for 4K) */
    val max4kGb get() = MAX_4K[choice("src_max4k_v2", 6).coerceIn(0, MAX_4K.size - 1)]
    val max1080Gb get() = MAX_1080[choice("src_max1080", 2).coerceIn(0, 3)]
    val hideCam get() = on("src_hide_cam", true)
    val hide720 get() = on("src_hide_720", true)
    val instantFirst get() = on("src_instant_first", true)

    // ---- Add-ons (Marquee only: the Stremio account is never changed) ----
    fun catalogsOn(addonId: String) = addonId !in set("addon_no_catalogs")
    fun streamsOn(addonId: String) = addonId !in set("addon_no_streams")
    fun setCatalogs(addonId: String, on: Boolean) = setSet("addon_no_catalogs", set("addon_no_catalogs").let { if (on) it - addonId else it + addonId })
    fun setStreams(addonId: String, on: Boolean) = setSet("addon_no_streams", set("addon_no_streams").let { if (on) it - addonId else it + addonId })

    /** An add-on that answers with sources (its manifest lists "stream") */
    fun givesSources(a: Addon) = a.manifest.optJSONArray("resources")?.let { arr ->
        (0 until arr.length()).any { val x = arr.opt(it); (x as? String ?: (x as? org.json.JSONObject)?.optString("name")) == "stream" } } == true

    /**
     * Settings → Add-ons order (Bikram, 2026-11-29): sources rank by resolution, then this order, then picture and
     * sound. Kept as add-on ids, one per line. Before any move: the account's own order;
     * an add-on added later goes after the ones already placed.
     */
    fun addonOrder(all: List<Addon>): List<Addon> {
        val saved = text("addon_order").lines().filter { it.isNotEmpty() }
        return all.filter { givesSources(it) && it.id != Emby.ADDON_ID }
            .sortedBy { saved.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }
    fun setAddonOrder(order: List<Addon>) { setText("addon_order", order.joinToString("\n") { it.id }); rankCache = null }

    @Volatile private var rankCache: Pair<List<Addon>, Map<String, Int>>? = null
    /** Where an add-on stands in [addonOrder] (0 is first); one that isn't listed goes after all of them */
    fun addonRank(addonId: String): Int {
        val all = Session.addons
        val c = rankCache?.takeIf { it.first === all } ?: (all to addonOrder(all).mapIndexed { i, a -> a.id to i }.toMap()).also { rankCache = it }
        return c.second[addonId] ?: Int.MAX_VALUE
    }

    // ---- Home ----
    val showAnime get() = on("anime", false)
    val showMovies get() = on("page_movies", true)
    val showShows get() = on("page_shows", true)
    val showLibrary get() = on("page_library", true)
    val continueFirst get() = on("cw_first", true)
    val hideWatched get() = on("hide_watched", false)

    // ---- Ratings ----
    val showImdb get() = on("r_imdb", true)

    // ---- Audio & subtitles ----
    /** null: the file's own first track ("Original") */
    val audioLanguage get() = listOf("en", null, "hi", "es")[choice("a_lang", 0).coerceIn(0, 3)]
    /** 0 auto, 1 always Dolby Digital (stereo and mono encoded too) */
    val soundOut get() = choice("sound_out", 0)
    /** Settings → Audio: decode TrueHD / DTS and send them on as Dolby Digital 5.1 (on), or pass them straight through where the TV's output takes them (off) */
    val convertTrueHd get() = on("conv_truehd", true)
    val convertDts get() = on("conv_dts", true)
    val nightMode get() = on("night", false)
    /** 0 off, 1 forced only, 2 always */
    val subtitles get() = choice("subs", 1)
    val subtitleLanguage get() = listOf("en", "hi", "es")[choice("sub_lang", 0).coerceIn(0, 2)]
    /** The viewer's own language, for the meta line's language tag: the audio language picked in Settings, else the
     *  subtitle language picked there, else the TV's system language (Bikram, 2026-12-06) */
    val homeLanguage: String get() = when {
        has("a_lang") && audioLanguage != null -> audioLanguage!!
        has("sub_lang") -> subtitleLanguage
        else -> java.util.Locale.getDefault().language
    }
    /** Which subtitle starts when several are in the language: one inside the video beats an add-on's; SDH beats plain */
    val subsFileFirst get() = on("sub_file_first", true)
    val subsSdhFirst get() = on("sub_sdh_first", true)
    /** Share of the picture's height */
    val subtitleSize get() = listOf(0.045f, 0.055f, 0.067f)[choice("sub_size", 0).coerceIn(0, 2)]
    val subtitleBox get() = choice("sub_bg", 0) == 1
    val matchFrameRate get() = on("match_fps", true)
    /**
     * Fast start, per add-on (Bikram, 2026-12-10): its films start from the front at once, the end index read on the side.
     * His own choice (Settings > Add-ons > OK) wins; with none, an add-on whose links are direct files is recommended (on)
     * and any other is off. "Direct" is learnt from the links the add-on has given (noteLinks).
     */
    fun fastFor(addonId: String): Boolean = when (addonId) {
        in set("fast_on") -> true
        in set("fast_off") -> false
        else -> recommended(addonId)
    }
    fun recommended(addonId: String) = addonId in set("fast_direct")
    fun setFast(addonId: String, on: Boolean) {
        setSet("fast_on", set("fast_on").let { if (on) it + addonId else it - addonId })
        setSet("fast_off", set("fast_off").let { if (on) it - addonId else it + addonId })
    }
    /** An add-on's link as it gives it: a direct file (no infoHash, not a "/resolve/" redirect) marks the add-on recommended */
    fun noteLinks(addonId: String, direct: Boolean) {
        if (direct != recommended(addonId)) setSet("fast_direct", set("fast_direct").let { if (direct) it + addonId else it - addonId })
    }
    /** Settings → Stream list → Rank sources by: false resolution then add-on order (default), true add-on order then resolution */
    val addonFirst get() = choice("rank_by", 0) == 1
    /** Settings → Subtitles: subtitles dimmed on HDR10, HLG and Dolby Vision video (as Nuvio does, one fixed level) */
    val subtitleHdrDim get() = on("sub_hdr_dim", false)

    // ---- Local library (Emby; the server, token and user are kept by [Emby]) ----
    val embyRows get() = on("emby_rows", true)
    /** 0 off, 1 when as good as the best add-on source, 2 always */
    val embyPrefer get() = choice("emby_prefer", 1).coerceIn(0, 2)

    // ---- Account & app ----
    val SCREENSAVER = listOf(0, 5, 10)
    val screensaverMin get() = SCREENSAVER[choice("screensaver", 1).coerceIn(0, 2)]
    val statsOverlay get() = on("stats_overlay", false)
}

/**
 * The Sources / Download filter, per title (Bikram, 2026-11-30): a show (all its episodes share it) or a film. It is
 * kept in memory only, never saved, so a filter set on a title page carries into the player's Sources panel for that
 * title and never reaches another title. A title not seen yet starts where Settings > Sources says.
 */
object TitleFilters {
    private const val KEEP = 30
    private val byTitle = LinkedHashMap<String, HashMap<String, Set<String>>>(16, 0.75f, true)
    fun has(title: String) = byTitle.containsKey(title)
    fun get(title: String, group: String): Set<String>? = byTitle[title]?.get(group)
    fun set(title: String, group: String, picked: Set<String>) {
        byTitle.getOrPut(title) { HashMap() }[group] = picked.toSet()
        while (byTitle.size > KEEP) byTitle.remove(byTitle.keys.first())
    }
}
