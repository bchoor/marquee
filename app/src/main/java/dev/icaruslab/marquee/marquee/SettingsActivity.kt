package dev.icaruslab.marquee.marquee

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import dev.icaruslab.marquee.BuildConfig
import dev.icaruslab.marquee.BuildConfigVersion
import dev.icaruslab.marquee.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Settings, as mocked: sections on the left, the chosen section's rows on the right.
 * Up and Down move; Right goes into the rows; OK flips a switch or opens the list of values;
 * Left or Back returns to the sections.
 * Everything is kept on the TV in the "marquee" preferences ([Prefs]).
 */
open class SettingsActivity : PageActivity() {
    override val area = "settings"
    override val pageBackground: Int get() = Ui.BG

    /** One row of a section */
    private sealed class Row(val title: String, val desc: String = "") {
        class Head(t: String) : Row(t)
        class Opt(t: String, d: String, val key: String, val options: List<String>, val default: Int, val after: () -> Unit = {}) : Row(t, d)
        class Sw(t: String, d: String, val key: String, val default: Boolean, val after: () -> Unit = {}) : Row(t, d)
        class Chips(t: String, d: String, val options: List<String>, val get: (Int) -> Boolean, val put: (Int, Boolean) -> Unit) : Row(t, d)
        class Info(t: String, d: String, val value: () -> String) : Row(t, d)
        class Action(t: String, d: String, val button: String, val run: (Row) -> Unit) : Row(t, d)
        /** Shown so the page matches the plan, but not working yet */
        class Soon(t: String, d: String) : Row(t, d)
        class AddonLine(val addon: Addon) : Row(addon.name)
        /** Settings → Home: one add-on catalog's row, its place on Home and whether it shows */
        class CatalogLine(val catalog: Catalog, t: String, val place: Int) : Row(t)
        class Meter : Row("")
        /** A strength bar: 1 to [steps] tenths, greyed and skipped by the remote while [gate] is off; OK grabs it, Left and Right change it, OK or Back lets go */
        class Slider(t: String, d: String, val key: String, val gate: String, val default: Int, val steps: Int, val after: () -> Unit = {}) : Row(t, d)
    }

    private class Section(val name: String, val icon: Int, val lede: String, val rows: () -> List<Row>)

    private lateinit var rail: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var ledeView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private val railItems = mutableListOf<LinearLayout>()
    private var current = 0
    private var rows: List<Row> = emptyList()
    /** The views of [rows], same order (null for rows the remote skips) */
    private val rowViews = mutableListOf<View?>()
    private var inRows = false
    /** Settings → Add-ons: the add-on picked up with OK on its number, moved with Up and Down until OK or Back drops it */
    private var moving: String? = null
    /** Settings → Home: the catalog row picked up (its key), moved with Up and Down until OK or Back drops it */
    private var movingRow: String? = null
    /** While a section's rows are rebuilt, focus passes through the rail for a moment: ignore that */
    private var rebuilding = false
    /** Settings → App → Dimmer strength while picked up: Left and Right change it */
    private var grabbed: String? = null

    private val sections by lazy { listOf(
        Section("Profiles", R.drawable.ic_mq_person, "Who is watching, and the accounts their profiles and add-ons come from.") { listOf(
            Row.Action("Watching now", "${Extensions.profileLabel(Extensions.profile)} · ${Extensions.accountLabel(Extensions.profile)} profile", "Switch") { ProfileUi.picker(this) },
            if (!Nuvio.signedIn) Row.Action("Nuvio account", "Not signed in: up to 6 profiles, each with its own add-ons", "Sign in") { startActivity(Intent(this, NuvioLoginActivity::class.java)) }
            else Row.Action("Nuvio account", "Signed in as ${Nuvio.email.ifEmpty { "your account" }} · profiles and add-ons from Nuvio", "Sign out") { nuvioSignOut() },
            if (Api.authKey == null) Row.Action("Stremio account", "Not signed in: one profile, with the account's add-ons", "Sign in") { startActivity(Intent(this, LoginActivity::class.java)) }
            else Row.Action("Stremio account", "Signed in on this TV · one profile, its add-ons", "Sign out") { signOut() },
        ) },
        Section("Player", R.drawable.ic_mq_play, "How far ahead Marquee loads, and what happens between episodes.") { listOf(
            Row.Sw("Match frame rate", "Switches the TV to 24p for films, where it can", "match_fps", true),
            Row.Head("Buffer"),
            Row.Opt("Load ahead", "Stop filling at whichever limit comes first", "buf_sec", Prefs.LOAD_AHEAD.map { "$it s" }, 1) { refreshMeter() },
            Row.Opt("Memory cap", "", "buf_mb", Prefs.MEMORY_CAP.map { "$it MB" }, 1) { refreshMeter() },
            Row.Meter(),
            Row.Opt("Start playing after", "Seconds loaded before the picture starts", "buf_start", Prefs.START_AFTER.map { "$it s" }, 0),
            Row.Head("Starting a film"),
            Row.Action("Start before index", "Starts a film at once and reads its index on the side. Pick the add-ons it is for: it suits some sources and slows others",
                Session.addons.filter { hasSources(it) && Prefs.fastFor(it.id) }.size.let { if (it == 0) "None" else "$it add-on${if (it > 1) "s" else ""}" }) { fastStartPicker() },
            Row.Head("Timeline"),
            Row.Opt("Preview pictures", "Pictures on the scrub card. Closer ones take more time and storage. Off: none. If your TV cannot run a second video decoder, thumbnails drop to one per minute.", "scrub_pics", listOf("Every 10 s", "Every 15 s", "Every 30 s", "Off"), 0),
            Row.Chips("Scrub steps", "A press of Left or Right moves the smallest one on; holding the key moves up to the next every 1.5 s", listOf("5 s", "10 s", "30 s", "1 min", "2 min"),
                { i -> Prefs.SCRUB_STEPS[i] in Prefs.scrubSteps },
                { i, on -> Prefs.setScrubStep(Prefs.SCRUB_STEPS[i], on) }),
            Row.Head("Episodes"),
            Row.Sw("Autoplay next episode", "A countdown on the last 30 s of the credits", "autoplay", true),
            Row.Soon("Skip intros", "Needs intro times for each episode: coming in a later release"),
            Row.Opt("Stop after", "Ask \"Still watching?\" after this many episodes with no button press", "still", listOf("Never", "2 episodes", "3 episodes", "5 episodes"), 2),
            Row.Opt("Resume where I left off", "", "resume", listOf("Always", "Ask", "Never"), 0),
        ) },
        Section("Audio & subtitles", R.drawable.ic_mq_tv, "Defaults for every title. The player's menu changes them for one film.") { listOf(
            Row.Head("Audio"),
            Row.Opt("Audio language", "", "a_lang", listOf("English", "Original", "Hindi", "Spanish"), 0),
            Row.Sw("Convert TrueHD", "On: decoded and sent as Dolby Digital 5.1, for TVs that won't pass TrueHD to the soundbar. Off: sent as it is, for a TV and a soundbar that plays TrueHD", "conv_truehd", true),
            Row.Sw("Convert DTS", "On: DTS and DTS-HD decoded and sent as Dolby Digital 5.1, for soundbars that can't play DTS (Bose). Off: sent as it is, for soundbars that play DTS", "conv_dts", true),
            Row.Opt("Sound output", "Always: stereo becomes Dolby Digital too, so the TV never switches its HDMI sound (the switch can leave some TVs silent)", "sound_out", listOf("Auto", "Always Dolby Digital"), 0),
            Row.Sw("Night mode", "Quieter explosions, louder voices (on sound the TV mixes, not on Dolby sent as is)", "night", false),
            Row.Head("Subtitles"),
            Row.Opt("Subtitles", "", "subs", listOf("Off", "Forced only", "Always"), 1),
            Row.Opt("Subtitle language", "", "sub_lang", listOf("English", "Hindi", "Spanish"), 0),
            Row.Sw("In the file first", "A subtitle track inside the video starts before an add-on's: it's timed to this exact release", "sub_file_first", true),
            Row.Sw("SDH first", "Subtitles that also describe sounds and music (for the hard of hearing) start before plain ones", "sub_sdh_first", true),
            Row.Opt("Size", "", "sub_size", listOf("Small", "Medium", "Large"), 0),
            Row.Opt("Background", "", "sub_bg", listOf("Shadow", "Box"), 0),
            Row.Sw("Dim on HDR and Dolby Vision", "Softer subtitles on bright HDR and Dolby Vision video", "sub_hdr_dim", false),
        ) },
        Section("Stream list", R.drawable.ic_mq_search, "Limits Marquee applies on the TV after the add-ons answer. Your add-ons are not changed.") { listOf(
            Row.Head("Defaults for the Filter button"),
            Row.Opt("Resolution", "", "src_res", listOf("All", "4K", "1080p"), 0),
            Row.Chips("Must have", "A source needs every one that is on", listOf("DV", "Atmos", "Instant"),
                { i -> listOf("DV", "Atmos", "Instant")[i] in Prefs.defaultMust },
                { i, on -> val n = listOf("DV", "Atmos", "Instant")[i]; Prefs.setSet("src_must", Prefs.defaultMust.let { if (on) it + n else it - n }) }),
            Row.Head("Limits"),
            Row.Opt("Sources per resolution", "The best ones by the ranking; the rest stay behind \"More\"", "src_per_res", listOf("3", "5", "10", "All"), 1),
            Row.Opt("Largest 4K file", "Bigger files go to the end of the list (under More), never hidden", "src_max4k_v2", Prefs.MAX_4K.map { if (it == 0) "No limit" else "$it GB" }, 6),
            Row.Opt("Largest 1080p file", "Bigger files go to the end of the list (under More), never hidden", "src_max1080", Prefs.MAX_1080.map { if (it == 0) "No limit" else "$it GB" }, 2),
            *(if (BuildConfig.PLAY) emptyArray() else arrayOf<Row>(Row.Sw("Hide CAM, TS and screeners", "", "src_hide_cam", true))),
            Row.Sw("Hide 720p when 1080p exists", "", "src_hide_720", true),
            Row.Sw("Instant sources first", "Within the same picture and sound", "src_instant_first", true),
            Row.Opt("Rank sources by", "The add-on order is set under Add-ons", "rank_by", listOf("Resolution, then add-on order", "Add-on order, then resolution"), 0),
        ) },
        Section("Add-ons", R.drawable.ic_mq_add, "Your Stremio account's add-ons. Switches change Marquee only. Sources rank by resolution, then this order (Stream list can put this order first): OK on an add-on moves it or turns it on or off.") {
            // the add-ons that give sources first, in their order (Settings → Add-ons order), then the rest as the account lists them
            val ordered = Prefs.addonOrder(Session.addons)
            listOf<Row>(Row.Head("Add-on")) + (ordered + (Session.addons - ordered.toSet())).map { Row.AddonLine(it) }
                .ifEmpty { listOf(Row.Info("Loading your add-ons…", "") { "" }) }
        },
        Section("Home", R.drawable.ic_mq_home, "Home has your own rows, then every add-on catalog in the add-ons' order; Movies and Shows list the same catalogs by type. The side menu and how Home shows them.") { listOf(
            Row.Head("Look"),
            Row.Opt("Skin", "How Home and the other pages of rows look. Modern: large art and bigger cards. Search and the player stay the same", "skin",
                dev.icaruslab.marquee.marquee.skin.Skins.all.map { it.name }, dev.icaruslab.marquee.marquee.skin.Skins.DEFAULT),
            Row.Head("Side menu"),
            Row.Chips("Pages", "Shown in the side menu", listOf("Movies", "Shows", "Anime", "My List"),
                { i -> Prefs.on(PAGE_KEYS[i], i != 2) }, { i, on -> Prefs.setOn(PAGE_KEYS[i], on); render() }),
            Row.Head("Home rows"),
            Row.Sw("Continue watching first", "", "cw_first", true),
            Row.Sw("Hide what I've watched", "In catalog rows (not in My List)", "hide_watched", false),
            Row.Soon("Play the trailer in the banner", "Coming in a later release"),
        ) + catalogRows() },
        Section("Ratings & tracking", R.drawable.ic_mq_bookmark, "Scores on posters and title pages, your Trakt account, and what TMDB adds.") { listOfNotNull(
            Row.Head("Ratings"),
            Row.Sw("IMDb score", "From Cinemeta, no key needed", "r_imdb", true),
            Row.Head("Trakt"),
            // each profile signs in to its own Trakt account, once on each TV
            if (Trakt.available) Row.Action("Trakt account", "${Extensions.profileLabel(Extensions.profile)}'s account on this TV · " +
                Trakt.userName.ifEmpty { Trakt.lost().takeIf { it > 0 }?.let { "signed out by Trakt on ${lostDay(it)} · sign in again" } ?: "not signed in" }, if (Trakt.userName.isEmpty()) "Sign in" else "Sign out") { if (Trakt.userName.isEmpty()) traktSignIn() else { Trakt.signOut(); render() } } else null,
            if (Trakt.available) Row.Sw("Show Trakt rows on Home", "Recommended and Trending from Trakt", "trakt_rows", true) else null,
            Row.Head("TMDB"),
            Row.Info("Built in, no key needed", "Gives cast rows, More like this, season trailers and Discover") { "" },
        ) },
        Section("Local library", R.drawable.ic_mq_movie, "Your own server, shown beside the add-ons.") { listOf(
            Row.Info("Media server", "Jellyfin") { Emby.server.removePrefix("http://").ifEmpty { "Not set: sign in to add it" } },
            if (Emby.signedIn) Row.Action("${Emby.serverName} account", "Signed in as ${Emby.userName} · stored on this TV only", "Sign out") { embySignOut() }
            else Row.Action("Media server account", "Sign in to Jellyfin to list your copies as sources and show their rows", "Sign in") { embySignIn() },
            Row.Sw("Show ${Emby.serverName} rows on Home", "Recently added movies and shows", "emby_rows", true),
            Row.Opt("Prefer my copy", "Put your own file first: when its resolution and picture match the best source, or always", "emby_prefer", listOf("Off", "When as good", "Always"), 1),
            Row.Head("Marquee server"),
            Row.Action("Server address", MarqueeServer.address.removePrefix("https://").removePrefix("http://").let { a ->
                if (a.isEmpty()) "Not set · your own Marquee server adds preview pictures to streams" else "$a · preview pictures for streams"
            }, if (MarqueeServer.connected) "Change" else "Add") { serverDialog() },
            Row.Action("Server token", if (MarqueeServer.token.isEmpty()) "Not set · the server's SERVER_TOKEN, or its server-token file" else "Set · sent only to your Marquee server",
                if (MarqueeServer.token.isEmpty()) "Add" else "Change") { tokenDialog() },
            *(if (!MarqueeServer.connected || MarqueeServer.token.isNotEmpty()) emptyArray() else arrayOf<Row>(
                Row.Action("Pair this TV", "Shows a code; approve it on your server's admin page and the token arrives by itself", "Pair") { showPairDialog { render() } })),
            // (the Play build has no Download button)
            *(if (BuildConfig.PLAY || !MarqueeServer.connected) emptyArray() else arrayOf<Row>(
                Row.Info("Downloads", "Through your Marquee server: titles your library doesn't have get a Download button") {
                    if (Downloads.extensions().isNotEmpty()) "On" else "Off · install a download extension on the server's Settings page"
                },
            )),
            *extensionRows().toTypedArray(),
        ) },
        // Live TV's own group
        Section("Live TV", R.drawable.ic_mq_tv, "Channels played full screen with the ◀ channel list.") { listOf(
            Row.Head("Channels"),
            Row.Action("Channel playlist", Prefs.text("live_playlist").ifEmpty { "None · paste an M3U address to fill Live TV" }, "Paste") {
                pasteKey("Channel playlist", "live_playlist", "The address of an M3U channel playlist (http or https). Live TV lists its channels.") { u ->
                    if (!u.startsWith("http://") && !u.startsWith("https://")) "That isn't an http or https address" else null
                }
            },
            Row.Action("Channel guide", Prefs.text("live_epg").ifEmpty { "None · paste an XMLTV address for what's on" }, "Paste") {
                pasteKey("Channel guide", "live_epg", "The address of an XMLTV guide (.xml or .xml.gz) for the playlist's channels.") { u ->
                    if (!u.startsWith("http://") && !u.startsWith("https://")) "That isn't an http or https address" else null
                }
            },
        ) },
        Section("App", R.drawable.ic_mq_settings, "") { listOfNotNull(
            Row.Opt("Screensaver", "Dim the screen when paused", "screensaver", listOf("Off", "5 min", "10 min"), 1),
            Row.Sw("Night dimmer", "Darkens every screen and the player", Night.ON, false) { grabbed = null; Night.refresh() },
            Row.Slider("Dimmer strength", "Off to 80% dark. OK to pick it up, Left and Right to change, OK to set", Night.STEP, Night.ON, Night.STEP_DEFAULT, Night.STEPS) { Night.refresh() },
            Row.Sw("Stream stats overlay", "Open Stream stats when a video starts (also on the player's Info button)", "stats_overlay", false),
            Row.Sw("Debug logging", "Adds debug and verbose lines to the log kept on this TV (for a bug hunt; info, warnings and errors are always kept). Off by default", "debug_logging", BuildConfig.DEBUG) {
                LogFile.debugLogging = Prefs.on("debug_logging", BuildConfig.DEBUG)
            },
            if (Diagnostics.available) Row.Sw("Send diagnostics", "When something fails, sends a report to Marquee's developer: this TV's model and video decoders and the app's log lines, without titles, searches, accounts or addresses", Diagnostics.ON, false) {
                // turning it on shows what a report holds
                if (Prefs.on(Diagnostics.ON, false)) LogReportView.show(this, "Close")
            } else null,
            if (Diagnostics.available) Row.Action("Send now", "For a problem the app didn't notice. You see the report first", "View") { LogReportView.show(this, "Cancel", { Diagnostics.send(Diagnostics.Kind.MANUAL) }) } else null,
            Row.Info("Version", "") { "Marquee ${BuildConfigVersion.name(this)}" },
            // the full build only: checks the newest release and installs it (Updater.kt; the Play build's stub is off)
            if (Updater.available) Row.Opt("Update channel", "Stable: public releases. Beta: also builds not yet released to everyone. Applies to the next check", "update_channel", listOf("Stable", "Beta"), 0) { Updater.reset() } else null,
            if (Updater.available) Row.Action("Updates", Updater.desc(), Updater.button()) { Updater.press(this) } else null,
        ) },
    ) }

    override fun onDestroy() {
        Updater.onChange = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        // the Updates row's text changes while it checks and downloads
        Updater.onChange = { if (!isDestroyed) render() }
        lifecycleScope.launch { val shared = Household.pull(); if (Trakt.refresh() || shared) render() }
        lifecycleScope.launch { loadExtensions() }
        // a browse page: the side menu's icons on the left, Settings' own sections beside them (mock: Settings is reached from the menu, Back opens it)
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(Ui.RAIL), 0, 0, 0) }
        rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(Ui.EDGE - Ui.RAIL - 12), dp(28), dp(14), dp(20))
            setBackgroundColor(Ui.SETTINGS_RAIL)
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; setPadding(dp(8), 0, 0, dp(18)) }
        brand.addView(label("Settings", 22f, bold = true))
        brand.addView(label("Marquee ${BuildConfigVersion.name(this)}", 11f, Ui.MUTED).apply { setPadding(dp(8), 0, 0, dp(3)) })
        rail.addView(brand)
        sections.forEachIndexed { i, s -> rail.addView(railItem(i, s)) }
        root.addView(rail, LinearLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.MATCH_PARENT))

        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(32), dp(28), dp(32), 0) }
        titleView = label("", 26f, bold = true)
        ledeView = label("", 12f, Ui.MUTED, lines = 2, reserve = true)
        panel.addView(titleView)
        panel.addView(ledeView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(14) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(48)); clipToPadding = false }
        scroll = vScroll(this, list).apply { isFocusable = false; clipToPadding = false }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(panel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        setFrame(root)
        // "testTraktQr" (debug): opens the Trakt sign-in at once (tools/screens/tests/trakt-qr.txt)
        if (BuildConfig.DEBUG && intent.hasExtra("testTraktQr")) traktSignIn()
        // debug (tools/screens/tests/qr-signin.sh): "testQuickConnect" (a Jellyfin address) opens Quick Connect at once;
        // "testServerPhone" opens the Marquee server dialog; "testJellyfinSignIn" ("server|user|password") signs in as the dialog's Sign in does
        if (BuildConfig.DEBUG) {
            intent.getStringExtra("testQuickConnect")?.let { quickConnect(it) }
            if (intent.hasExtra("testServerPhone")) serverDialog()
            intent.getStringExtra("testJellyfinSignIn")?.split('|')?.takeIf { it.size == 3 }?.let { (sv, u, pw) -> lifecycleScope.launch {
                try { Emby.signIn(sv, u, pw); Timber.tag("MarqueeQr").i("password sign-in ok"); shareJellyfin() } catch (e: Exception) { Timber.tag("MarqueeQr").i("password sign-in failed ${e.message}") }
                render()
            } }
        }
        // the zones (nav-spec.md): the section names beside their rows; both step on their own
        val sections = zone("sections", rail) {
            step = { f, dir, _ -> stepKeys(f, dir) }
            right = Exit.Do { enterRows() }
            entry = { railItems.getOrNull(current) }
        }
        val options = zone("options", list) {
            step = { f, dir, _ -> stepKeys(f, dir) }
            left = Exit.Do { if (!drop()) toRail() }
            back = Exit.Do { if (!drop()) toRail() }
        }
        zones(sections, sections, options)
        // "section" opens that section (a notice's Reconnect; debug tests: "testSection", tools/screens/tests/qr-signin.sh)
        val asked = intent.getStringExtra("section") ?: if (BuildConfig.DEBUG) intent.getStringExtra("testSection") else null
        val first = this.sections.indexOfFirst { it.name == asked }.coerceAtLeast(0)
        show(first)
        railItems[first].requestFocus()
        if (intent.getBooleanExtra(TRAKT_SIGN_IN, false) && Trakt.available) traktSignIn()
        // the add-ons are read again when Settings opened before Home loaded them
        if (Session.addons.isEmpty()) lifecycleScope.launch { Session.ensureAddons(); if (this@SettingsActivity.sections[current].name in listOf("Add-ons", "Home")) render() }
    }

    /** Back: from a section's rows to its name; from the names, the side menu (then Back exits Marquee) */


    private fun railItem(i: Int, s: Section): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        isFocusable = true
        isClickable = true
        contentDescription = s.name
        val ic = ImageView(context).apply { setImageResource(s.icon) }
        addView(ic, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
        val t = context.label(s.name, 15f, bold = true)
        addView(t)
        setOnFocusChangeListener { _, has -> if (rebuilding) return@setOnFocusChangeListener; if (has) { inRows = false; if (current != i) show(i) }; paintRail() }
        setOnClickListener { enterRows() }
        railItems.add(this)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) }
    }

    private fun paintRail() {
        railItems.forEachIndexed { i, item ->
            val focused = item.isFocused
            val here = i == current
            item.background = when {
                focused -> round(Color.WHITE, 8, this, 2, Ui.ACCENT)
                here -> round(Ui.SURFACE, 8, this)
                else -> null
            }
            val fg = if (focused) Ui.BG else if (here) Ui.TEXT else Ui.MUTED
            (item.getChildAt(0) as ImageView).imageTintList = android.content.res.ColorStateList.valueOf(fg)
            (item.getChildAt(1) as TextView).setTextColor(fg)
        }
    }

    private fun show(i: Int) {
        current = i
        moving = null
        grabbed = null
        titleView.text = sections[i].name
        ledeView.text = sections[i].lede
        ledeView.visibility = if (sections[i].lede.isEmpty()) View.GONE else View.VISIBLE
        render()
        scroll.scrollTo(0, 0)
        paintRail()
    }

    /** Builds the section's rows again (after a change that alters them), keeping the remote's place */
    private fun render() {
        // a load that finishes inside onCreate, before the page is built (Extensions.list() with no server returns at once): onCreate draws it
        if (!::list.isInitialized) return
        val focusedIndex = rowViews.indexOfFirst { it?.isFocused == true }
        val stay = inRows && focusedIndex >= 0
        rebuilding = stay
        rows = sections[current].rows()
        // debug: what the Trakt rows say and which users this TV knows, for tools/screens/tests/trakt-app.sh
        if (LogFile.debugLogging) sections.firstOrNull { it.name == "Ratings & tracking" }?.let { s -> Timber.tag("MarqueeTrakt").d("settings: " +
            s.rows().filter { it.title.startsWith("Trakt") }.joinToString(" | ") { "${it.title}=${it.desc}" } + " | profiles=" + (listOf("") + Extensions.profiles).joinToString(",") { Extensions.profileLabel(it) }) }
        // debug: the Profiles rows in order, for tools/screens/tests/accounts.sh (P5)
        if (LogFile.debugLogging) sections.firstOrNull { it.name == "Profiles" }?.let { s -> Timber.tag("MarqueeProfile").d("account rows: " + s.rows().joinToString(" | ") { it.title }) }
        if (LogFile.debugLogging && rows.any { it is Row.AddonLine }) Timber.tag("MarqueeOrder").d("rows: " + rows.filterIsInstance<Row.AddonLine>().joinToString(" | ") { r ->
            val n = Prefs.addonOrder(Session.addons).indexOfFirst { it.id == r.addon.id }
            "${if (n >= 0) "${n + 1}" else "·"} ${r.addon.name}${if (moving == r.addon.id) " (moving)" else ""}" })
        // debug: every section's row titles, for tools/screens/tests/home-hub.sh (C10)
        if (LogFile.debugLogging) Timber.tag("MarqueeSettings").d("all rows: " + sections.joinToString(" | ") { s -> s.rows().joinToString(" | ") { it.title } })
        // debug: the shown section and its rows, for tools/screens/tests/settings-rework.sh
        if (LogFile.debugLogging) Timber.tag("MarqueeSettings").d("section ${sections[current].name}: " + rows.filter { it !is Row.Head && it !is Row.Meter }.joinToString(" | ") { r ->
            r.title + when (r) { is Row.Opt -> "=" + r.options[Prefs.choice(r.key, r.default).coerceIn(0, r.options.size - 1)]; is Row.Sw -> "=" + (if (Prefs.on(r.key, r.default)) "on" else "off"); is Row.Slider -> "=" + Prefs.choice(r.key, r.default) * 10 + "%" + (if (Prefs.on(r.gate, false)) "" else " (greyed)"); else -> "" } })
        list.removeAllViews() // why: one section of a few dozen rows at most, rebuilt only after a setting changes (never on a remote move), keeping the remote on its row
        rowViews.clear()
        if (rows.any { it is Row.AddonLine }) list.addView(addonHeader())
        for (r in rows) {
            val v = viewFor(r)
            rowViews.add(if (r is Row.Head || r is Row.Meter || (r is Row.Slider && !Prefs.on(r.gate, false))) null else v)
            if (r is Row.Head && rows.any { it is Row.AddonLine }) continue
            list.addView(v)
        }
        if (stay) {
            // an add-on being moved keeps the remote on it at its new place
            val movedAt = moving?.let { id -> rows.indexOfFirst { it is Row.AddonLine && it.addon.id == id } }?.takeIf { it >= 0 }
            (rowViews.getOrNull(movedAt ?: focusedIndex) ?: rowViews.lastOrNull { it != null })?.requestFocus()
            inRows = true
        }
        rebuilding = false
    }

    private fun addonHeader(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(14), 0, dp(14), dp(6))
        addView(View(context), LinearLayout.LayoutParams(dp(NUM), 1))
        addView(label("Add-on (sources in this order)", 11f, Ui.MUTED), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(label("Catalogs", 11f, Ui.MUTED).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(COL), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(label("Sources & subtitles", 11f, Ui.MUTED).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(COL), ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // ---- Rows ----
    private fun rowBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(10))
        isFocusable = true
        isClickable = true
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(Ui.SURFACE_2, 8, this@SettingsActivity, 2, Ui.ACCENT))
            addState(intArrayOf(), round(Ui.SURFACE, 8, this@SettingsActivity))
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) }
        setOnFocusChangeListener { v, has -> if (has) { inRows = true; (v.parent as? ViewGroup)?.let { p -> paneSeen("settings", v, p.indexOfChild(v), p.childCount) } } }
    }

    private fun words(box: LinearLayout, title: String, desc: String, dim: Boolean = false) {
        val w = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        w.addView(label(title, 14f, if (dim) Ui.MUTED else Ui.TEXT, bold = true))
        if (desc.isNotEmpty()) w.addView(label(desc, 11f, Ui.MUTED, lines = 2).apply { setPadding(0, dp(3), 0, 0) })
        box.addView(w, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun valueText(text: String, color: Int = Ui.PEACH) = label(text, 13f, color, bold = true).apply {
        setPadding(dp(12), dp(5), dp(12), dp(5))
        background = round(Ui.BG, 14, this@SettingsActivity)
    }

    private fun viewFor(r: Row): View = when (r) {
        is Row.Head -> label(r.title.uppercase(), 11f, Ui.PEACH, bold = true).apply { letterSpacing = 0.08f; setPadding(dp(4), dp(12), 0, dp(6)) }
        is Row.Opt -> rowBox().apply {
            words(this, r.title, r.desc.ifEmpty { if (r.key == "buf_mb") capNote() else "" })
            val i = Prefs.choice(r.key, r.default).coerceIn(0, r.options.size - 1)
            addView(valueText(r.options[i], if (r.key == "buf_mb" && Prefs.MEMORY_CAP[i] >= 256) Ui.WARN else Ui.PEACH))
            addView(label("›", 18f, Ui.ACCENT, bold = true).apply { tag = "arrow"; setPadding(dp(8), 0, 0, 0) })
            setOnClickListener { pick(r) }
        }
        is Row.Sw -> rowBox().apply {
            words(this, r.title, r.desc)
            addView(switchView(Prefs.on(r.key, r.default)))
            setOnClickListener { Prefs.setOn(r.key, !Prefs.on(r.key, r.default)); r.after(); render() }
        }
        is Row.Chips -> rowBox().apply {
            words(this, r.title, r.desc)
            addView(valueText(r.options.indices.filter { r.get(it) }.joinToString(", ") { r.options[it] }.ifEmpty { "None" }))
            addView(label("›", 18f, Ui.ACCENT, bold = true).apply { tag = "arrow"; setPadding(dp(8), 0, 0, 0) })
            setOnClickListener { tick(r) }
        }
        is Row.Info -> rowBox().apply {
            words(this, r.title, r.desc)
            addView(label(r.value(), 13f, Ui.MUTED, bold = true))
        }
        is Row.Action -> rowBox().apply {
            words(this, r.title, r.desc)
            addView(valueText(r.button, Ui.ACCENT))
            setOnClickListener { r.run(r) }
        }
        is Row.Soon -> rowBox().apply {
            words(this, r.title, r.desc, dim = true)
            addView(soonChip())
        }
        is Row.AddonLine -> rowBox().apply {
            val a = r.addon
            val rank = Prefs.addonOrder(Session.addons).indexOfFirst { it.id == a.id }
            val lifted = moving == a.id
            // the number: the add-on's place in the order (only add-ons that give sources have one)
            addView(label(if (rank >= 0) "${rank + 1}" else "·", 12f, if (lifted) Ui.BG else Ui.PEACH, bold = true).apply {
                tag = "num"
                gravity = Gravity.CENTER
                background = round(if (lifted) Ui.ACCENT else Ui.BG, 12, this@SettingsActivity)
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(NUM - 24) })
            words(this, a.name, if (lifted) "▲ ▼ to move · OK to drop" else addonNote(a))
            if (lifted) background = round(Ui.SURFACE_2, 8, this@SettingsActivity, 2, Ui.ACCENT)
            val cells = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; tag = "cells" }
            cells.addView(cellView(if (a.homeCatalogs().isEmpty()) null else Prefs.catalogsOn(a.id)), LinearLayout.LayoutParams(dp(COL), ViewGroup.LayoutParams.WRAP_CONTENT))
            cells.addView(cellView(if (!hasSources(a)) null else Prefs.streamsOn(a.id)), LinearLayout.LayoutParams(dp(COL), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(cells)
            setOnClickListener { if (!drop()) addonMenu(a, rank >= 0) }
        }
        is Row.CatalogLine -> rowBox().apply {
            val lifted = movingRow == HomeCatalogs.key(r.catalog)
            val on = HomeCatalogs.on(r.catalog)
            addView(label("${r.place + 1}", 12f, if (lifted) Ui.BG else Ui.PEACH, bold = true).apply {
                gravity = Gravity.CENTER
                background = round(if (lifted) Ui.ACCENT else Ui.BG, 12, this@SettingsActivity)
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(NUM - 24) })
            words(this, r.title, if (lifted) "▲ ▼ to move · OK to drop" else r.catalog.addon.name, dim = !on)
            if (lifted) background = round(Ui.SURFACE_2, 8, this@SettingsActivity, 2, Ui.ACCENT)
            addView(switchView(on))
            setOnClickListener { if (!drop()) catalogMenu(r) }
        }
        is Row.Meter -> meterView()
        is Row.Slider -> sliderView(r)
    }

    /** The strength row: tenths as blocks, the percent beside them; greyed (and unreachable) while its switch is off */
    private fun sliderView(r: Row.Slider): View = rowBox().apply {
        val live = Prefs.on(r.gate, false)
        val held = live && grabbed == r.key
        val at = Prefs.choice(r.key, r.default).coerceIn(1, r.steps)
        words(this, r.title, if (held) "Left and Right change it · OK or Back to set" else r.desc)
        val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        for (n in 1..r.steps) bar.addView(View(context).apply { background = round(if (n <= at) Ui.ACCENT else Ui.SWITCH_OFF, 3, this@SettingsActivity) },
            LinearLayout.LayoutParams(dp(14), dp(10)).apply { marginEnd = dp(3) })
        addView(label("◀", 14f, if (held) Ui.ACCENT else Ui.MUTED, bold = true).apply { setPadding(dp(4), 0, dp(8), 0) })
        addView(bar)
        addView(label("▶", 14f, if (held) Ui.ACCENT else Ui.MUTED, bold = true).apply { setPadding(dp(8), 0, dp(8), 0) })
        addView(valueText("${at * 10}%"))
        if (!live) { alpha = 0.4f; isFocusable = false; isClickable = false }
        else setOnClickListener { grabbed = if (held) null else r.key; render() }
    }

    /** Moves the picked-up strength one tenth ([by] -1 or +1), keeps it, and dims the open screens at once */
    private fun nudge(r: Row.Slider, by: Int) {
        val now = Prefs.choice(r.key, r.default).coerceIn(1, r.steps)
        val to = (now + by).coerceIn(1, r.steps)
        if (to == now) return
        Prefs.setChoice(r.key, to)
        r.after()
        render()
    }

    private fun hasSources(a: Addon) = listOf("stream", "subtitles").any { res -> a.manifest.optJSONArray("resources")?.let { arr ->
        (0 until arr.length()).any { val x = arr.opt(it); (x as? String ?: (x as? org.json.JSONObject)?.optString("name")) == res } } == true }

    private fun addonNote(a: Addon): String = listOfNotNull(
        "Catalogs".takeIf { a.homeCatalogs().isNotEmpty() },
        "Sources".takeIf { a.supportsAny("stream") },
        "Subtitles".takeIf { a.supportsAny("subtitles") },
        "Details".takeIf { a.supportsAny("meta") },
    ).joinToString(", ").ifEmpty { a.manifest.optString("description").take(60) }

    private fun Addon.supportsAny(res: String) = manifest.optJSONArray("resources")?.let { arr ->
        (0 until arr.length()).any { val x = arr.opt(it); (x as? String ?: (x as? org.json.JSONObject)?.optString("name")) == res } } == true

    private fun switchView(on: Boolean): View = FrameLayout(this).apply {
        background = round(if (on) Ui.ACCENT else Ui.SWITCH_OFF, 12, this@SettingsActivity)
        addView(View(context).apply { background = round(if (on) Color.WHITE else Ui.KNOB_OFF, 9, this@SettingsActivity) },
            FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER_VERTICAL or if (on) Gravity.END else Gravity.START).apply { marginStart = dp(3); marginEnd = dp(3) })
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(24))
    }

    private fun cellView(on: Boolean?): View = FrameLayout(this).apply {
        if (on == null) addView(label("—", 14f, Ui.DASH).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        else addView(switchView(on).apply { layoutParams = FrameLayout.LayoutParams(dp(42), dp(24), Gravity.CENTER) })
        setPadding(0, dp(3), 0, dp(3))
    }

    /** Drops the add-on being moved where it is (its order was saved at each step); false when none was */
    private fun drop(): Boolean {
        if (grabbed != null) { grabbed = null; render(); return true }
        if (movingRow != null) { movingRow = null; render(); return true }
        if (moving == null) return false
        moving = null
        render()
        return true
    }

    /** Moves the picked-up add-on one place up ([by] -1) or down (+1) in the order, and saves it */
    private fun move(by: Int) {
        val id = moving ?: return
        val order = Prefs.addonOrder(Session.addons).toMutableList()
        val at = order.indexOfFirst { it.id == id }
        val to = at + by
        if (at < 0 || to !in order.indices) return
        order.add(to, order.removeAt(at))
        Prefs.setAddonOrder(order)
        if (LogFile.debugLogging) Timber.tag("MarqueeOrder").d("order: ${order.joinToString(",") { it.id }}")
        render()
    }

    // ---- Buffer memory ----
    private fun freeMb(): Long {
        val info = ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        return info.availMem / 1_048_576
    }

    private fun capNote(): String {
        val mb = Prefs.memoryCapMb
        return if (mb >= 256) "Risky on this TV: it may close other apps or Marquee itself" else "A 100 Mbps remux fills $mb MB in about ${(mb / 12.5).toInt()} s"
    }

    private fun meterView(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        tag = "meter"
        setPadding(dp(14), dp(2), dp(14), dp(10))
        fillMeter(this)
    }

    private fun fillMeter(box: LinearLayout) {
        box.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        val free = freeMb().coerceAtLeast(1)
        val cap = Prefs.memoryCapMb
        val risky = cap >= 256
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; background = round(Ui.BG, 4, this@SettingsActivity); clipToOutline = true }
        val share = (cap.toFloat() / free).coerceIn(0.02f, 1f)
        bar.addView(View(this).apply { background = round(if (risky) Ui.WARN else Ui.ACCENT, 4, this@SettingsActivity) }, LinearLayout.LayoutParams(0, dp(8), share))
        bar.addView(View(this), LinearLayout.LayoutParams(0, dp(8), 1f - share))
        box.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)))
        val webS = minOf(Prefs.loadAheadS, cap) // an 8 Mbps file is 1 MB a second
        box.addView(label("Buffer up to $cap MB of the $free MB the TV has free now · remux ≈ ${(cap / 12.5).toInt()} s ahead · 8 Mbps web file: ${webS} s",
            11f, if (cap > free) Ui.WARN else Ui.MUTED, lines = 2).apply { setPadding(0, dp(5), 0, 0) })
    }

    private fun refreshMeter() { list.findViewWithTag<LinearLayout>("meter")?.let { fillMeter(it) } }

    // ---- Changing values: OK opens a stock list ----
    /** One value of [r]: the stock single-choice list, the saved one ticked; Back changes nothing */
    private fun pick(r: Row.Opt) {
        val now = Prefs.choice(r.key, r.default).coerceIn(0, r.options.size - 1)
        AlertDialog.Builder(this)
            .setTitle(r.title)
            .setSingleChoiceItems(r.options.toTypedArray(), now) { d, i ->
                d.dismiss()
                if (i == now) return@setSingleChoiceItems
                Prefs.setChoice(r.key, i)
                if (LogFile.debugLogging) Timber.tag("MarqueeSettings").d("set ${r.key}=${r.options[i]}")
                r.after()
                render()
            }
            .show()
    }

    /** Several values of [r] at once: the stock tick list, each tick saved as it is made */
    private fun tick(r: Row.Chips) {
        AlertDialog.Builder(this)
            .setTitle(r.title)
            .setMultiChoiceItems(r.options.toTypedArray(), BooleanArray(r.options.size) { r.get(it) }) { _, i, on ->
                r.put(i, on)
                if (LogFile.debugLogging) Timber.tag("MarqueeSettings").d("tick ${r.title}: ${r.options[i]}=$on")
            }
            .setPositiveButton("OK", null)
            .setOnDismissListener { render() }
            .show()
    }

    /** Fast start: the add-ons it is on for, several at once (all off until picked) */
    private fun fastStartPicker() {
        val all = Session.addons.filter { hasSources(it) }
        if (all.isEmpty()) return
        val on = BooleanArray(all.size) { Prefs.fastFor(all[it].id) }
        AlertDialog.Builder(this)
            .setTitle("Start before index for")
            .setMultiChoiceItems(all.map { it.name }.toTypedArray(), on) { _, i, checked -> on[i] = checked; Prefs.setFast(all[i].id, checked) }
            .setPositiveButton("OK", null)
            .setOnDismissListener { render() }
            .show()
    }

    /**
     * The add-ons' catalogs as Home lists them, after Home's own rows: OK turns one off or picks it up to move it.
     * The same rows (by type) fill Movies and Shows.
     */
    private fun catalogRows(): List<Row> {
        val all = HomeCatalogs.all(Session.addons)
        if (all.isEmpty()) return emptyList()
        val titles = HomeCatalogs.titles(all)
        return listOf<Row>(Row.Head("Catalog rows")) +
            all.mapIndexed { i, c -> Row.CatalogLine(c, titles[i], i) } +
            (if (HomeCatalogs.changed()) listOf<Row>(Row.Action("Reset catalog rows", "Every row on, in the add-ons' order", "Reset") { HomeCatalogs.reset(); movingRow = null; render() }) else emptyList())
    }

    /** OK on a catalog row: turn it off or on, or pick it up to move it */
    private fun catalogMenu(r: Row.CatalogLine) {
        val on = HomeCatalogs.on(r.catalog)
        val items = listOf("Move", if (on) "Hide this row" else "Show this row")
        AlertDialog.Builder(this)
            .setTitle(r.title)
            .setItems(items.toTypedArray()) { _, i ->
                if (i == 0) movingRow = HomeCatalogs.key(r.catalog) else HomeCatalogs.setOn(r.catalog, !on)
                render()
            }
            .show()
    }

    /** Moves the picked-up catalog row one place up ([by] -1) or down (+1), and keeps the order */
    private fun moveRow(by: Int) {
        val key = movingRow ?: return
        val all = HomeCatalogs.all(Session.addons)
        val c = all.firstOrNull { HomeCatalogs.key(it) == key } ?: return
        HomeCatalogs.move(all, c, by)
        render()
        // the remote stays on the moved row
        val at = rows.indexOfFirst { it is Row.CatalogLine && HomeCatalogs.key(it.catalog) == key }
        rowViews.getOrNull(at)?.let { v -> v.requestFocus(); scroll.post { scroll.smoothScrollTo(0, (v.top - scroll.height / 3).coerceAtLeast(0)) } }
    }

    /** OK on an add-on: move it in the order, or turn its catalogs or its sources and subtitles on or off */
    private fun addonMenu(a: Addon, ranked: Boolean) {
        val items = listOfNotNull(
            "Move".takeIf { ranked },
            ("Catalogs: " + if (Prefs.catalogsOn(a.id)) "On" else "Off").takeIf { a.homeCatalogs().isNotEmpty() },
            ("Sources & subtitles: " + if (Prefs.streamsOn(a.id)) "On" else "Off").takeIf { hasSources(a) },
        )
        if (items.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(a.name)
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    items[i] == "Move" -> moving = a.id
                    items[i].startsWith("Catalogs") -> Prefs.setCatalogs(a.id, !Prefs.catalogsOn(a.id))
                    else -> Prefs.setStreams(a.id, !Prefs.streamsOn(a.id))
                }
                render()
            }
            .show()
    }

    private fun enterRows() {
        val first = rowViews.indexOfFirst { it != null }
        if (first < 0) return
        rowViews[first]?.requestFocus()
    }

    private fun toRail() {
        inRows = false
        railItems[current].requestFocus()
    }

    /** The section names and the rows step on their own; false: the zone's exit (Left from a row) */
    private fun stepKeys(f: View, dir: Int): Boolean? {
        val code = when (dir) {
            View.FOCUS_UP -> KeyEvent.KEYCODE_DPAD_UP
            View.FOCUS_DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            View.FOCUS_LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            else -> KeyEvent.KEYCODE_DPAD_RIGHT
        }
        val railIndex = railItems.indexOf(f)
        if (railIndex >= 0) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> railItems.getOrNull(railIndex - 1)?.requestFocus()
                KeyEvent.KEYCODE_DPAD_DOWN -> railItems.getOrNull(railIndex + 1)?.requestFocus()
                else -> return false
            }
            return true
        }
        val i = rowViews.indexOf(f)
        if (i < 0) return null
        val r = rows[i]
        // the dimmer strength picked up: Left and Right change it, Up and Down stay put
        if (r is Row.Slider && grabbed == r.key) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> nudge(r, -1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> nudge(r, +1)
            }
            return true
        }
        // a catalog row picked up: Up and Down move it, Left and Right do nothing
        if (movingRow != null && r is Row.CatalogLine) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> moveRow(-1)
                KeyEvent.KEYCODE_DPAD_DOWN -> moveRow(+1)
            }
            return true
        }
        // an add-on picked up: Up and Down move it, Left and Right do nothing
        if (moving != null && r is Row.AddonLine) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> move(-1)
                KeyEvent.KEYCODE_DPAD_DOWN -> move(+1)
            }
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> (i - 1 downTo 0).firstOrNull { rowViews[it] != null }?.let { rowViews[it]?.requestFocus() }
                ?: scroll.smoothScrollTo(0, 0)
            KeyEvent.KEYCODE_DPAD_DOWN -> (i + 1 until rowViews.size).firstOrNull { rowViews[it] != null }?.let { rowViews[it]?.requestFocus() }
            // Left always goes back to the section names; Right has nothing to do in the rows (OK changes a value)
            KeyEvent.KEYCODE_DPAD_LEFT -> return false
            KeyEvent.KEYCODE_DPAD_RIGHT -> {}
            else -> return false
        }
        return true
    }

    // ---- Actions ----
    // ---- Extensions and profiles (shown only when the Marquee server has extensions: otherwise Settings is as before) ----
    /** The server's extensions, and whether each turned-on one is signed in */
    private var extensions: List<Extensions.Info> = emptyList()
    private val extensionSigned = HashMap<String, Pair<Boolean, String>>()

    private suspend fun loadExtensions() {
        extensions = Extensions.list()
        for (p in extensions) if (Extensions.isOn(p.id) && p.signIn) extensionSigned[p.id] = Extensions.signedIn(p.id)
        if (extensions.isNotEmpty() || Extensions.profile.isNotEmpty()) render()
    }

    /** Settings → Local library → Extensions: each extension on or off, and its sign-in */
    private fun extensionRows(): List<Row> {
        if (extensions.isEmpty()) return emptyList()
        val out = mutableListOf<Row>(Row.Head("Extensions"))
        for (p in extensions) {
            val on = Extensions.isOn(p.id)
            val state = when {
                !p.up -> "Not answering on the server"
                !on -> "Off"
                !p.signIn -> "On" + if (Extensions.hasRows(p.id)) " · its page is in the side menu" else ""
                else -> extensionSigned[p.id]?.let { (yes, who) -> if (yes) "On · signed in" + (if (who.isNotEmpty()) " as $who" else "") else "On · not signed in" } ?: "On · checking…"
            }
            out += Row.Action(p.name, state, if (on) "Turn off" else "Turn on") {
                Extensions.setOn(p.id, p.name, !on)
                Session.addons = emptyList() // Home asks for the add-ons again, with this extension or without it
                if (!on && p.signIn) lifecycleScope.launch { extensionSigned[p.id] = Extensions.signedIn(p.id); render() }
                render()
            }
            if (on && p.signIn && extensionSigned[p.id]?.first == false)
                out += Row.Action("Sign in to ${p.name}", "Shows a code to enter on ${p.name}'s activation page, on your phone", "Sign in") { extensionSignIn(p) }
        }
        return out
    }

    /** "Dec 15" */
    private fun lostDay(ms: Long) = java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date(ms))

    private fun traktSignIn() = lifecycleScope.launch {
        val c = Trakt.startSignIn() ?: run {
            Toast.makeText(this@SettingsActivity, "Trakt didn't give a sign-in code. Check the Trakt app's Client ID.", Toast.LENGTH_LONG).show(); return@launch
        }
        codeDialog("Sign in to Trakt", c.user, c.url, c.intervalS, qr = "${c.url}?user_code=${c.user}") { Trakt.pollSignIn(c) }
    }

    private fun extensionSignIn(p: Extensions.Info) = lifecycleScope.launch {
        val c = Extensions.signInStart(p.id) ?: run {
            Toast.makeText(this@SettingsActivity, "${p.name} didn't give a sign-in code", Toast.LENGTH_LONG).show(); return@launch
        }
        codeDialog("Sign in to ${p.name}", c.code, c.url, c.intervalS) {
            Extensions.signInPoll(p.id).also { if (it == "done") extensionSigned[p.id] = Extensions.signedIn(p.id) }
        }
    }

    /** A device code to enter on a phone; [poll] says "pending", "done" or anything else (stop) every [everyS] seconds */
    private fun codeDialog(title: String, code: String, url: String, everyS: Int, qr: String? = null, poll: suspend () -> String) {
        var job: Job? = null
        val d = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("Scan the code with your phone, or open\n$url\nand enter\n\n$code")
            .apply { if (qr != null && LogFile.debugLogging) { Timber.tag("MarqueeTrakt").d("qr $qr"); Timber.tag("MarqueeQr").d("qr $qr") } }
            .apply { if (qr != null) setView(ImageView(this@SettingsActivity).apply { setBackgroundColor(Color.WHITE); val q = dp(8); setPadding(q, q, q, q); setImageBitmap(qrBitmap(qr, dp(200))) }) }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { job?.cancel() }
            .show()
        job = lifecycleScope.launch {
            repeat(120) {
                delay(everyS * 1000L)
                when (poll()) {
                    "pending" -> {}
                    "done" -> { d.dismiss(); Toast.makeText(this@SettingsActivity, "Signed in", Toast.LENGTH_SHORT).show(); render(); return@launch }
                    else -> { d.dismiss(); Toast.makeText(this@SettingsActivity, "The code ran out. Try again.", Toast.LENGTH_LONG).show(); return@launch }
                }
            }
            d.dismiss()
        }
    }

    private fun qrBitmap(text: String, size: Int): android.graphics.Bitmap {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
        return android.graphics.Bitmap.createBitmap(IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }, size, size, android.graphics.Bitmap.Config.RGB_565)
    }

    /** Server, user and password typed on the TV; only the token the server gives back is kept */
    private fun embySignIn() {
        fun field(text: String, hint: String, password: Boolean = false) = EditText(this).apply {
            setText(text)
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
            // isSingleLine resets the transformation, which would show the password in clear
            if (password) transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        }
        val server = field(Emby.server.removePrefix("http://"), "Server, such as 192.168.1.10:8096")
        val user = field(Emby.userName, "User name")
        val password = field("", "Password", password = true).apply { imeOptions = EditorInfo.IME_ACTION_DONE }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(server); addView(user); addView(password)
        }
        AlertDialog.Builder(this)
            .setTitle("Sign in to Jellyfin")
            .setMessage("Your Jellyfin server and user. The password goes to that server only; Marquee keeps the session it gives back, on this TV.")
            .setView(box)
            .setPositiveButton("Sign in") { _, _ ->
                Toast.makeText(this, "Signing in…", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    try {
                        Emby.signIn(server.text.toString(), user.text.toString().trim(), password.text.toString())
                        Toast.makeText(this@SettingsActivity, "Signed in to ${Emby.serverName} as ${Emby.userName}", Toast.LENGTH_LONG).show()
                        shareJellyfin()
                    } catch (e: Exception) {
                        Toast.makeText(this@SettingsActivity, "Sign-in failed (${e.message}).", Toast.LENGTH_LONG).show()
                    }
                    render()
                }
            }
            .setNeutralButton("Quick Connect") { _, _ -> quickConnect(server.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
        user.requestFocus()
    }

    /** Jellyfin's Quick Connect: a code (and a QR to Jellyfin's approve page) for a phone signed in to that server */
    private fun quickConnect(serverText: String) = lifecycleScope.launch {
        val q = try { Emby.quickConnectStart(serverText) } catch (e: Exception) {
            Toast.makeText(this@SettingsActivity, "Sign-in failed (${e.message}).", Toast.LENGTH_LONG).show(); render(); return@launch
        }
        val page = q.server + "/web/#/quickconnect"
        codeDialog("Sign in to ${Emby.serverName}", q.code, page, 3, qr = "$page?code=${q.code}") {
            Emby.quickConnectPoll(q).also { if (it == "done") shareJellyfin() }
        }
    }

    /** A Jellyfin sign-in made here goes to the Nuvio profile in use, so the account's other TVs have it too */
    private fun shareJellyfin() = lifecycleScope.launch {
        try { NuvioSync.pushJellyfin() } catch (e: Exception) { if (LogFile.debugLogging) Timber.tag("MarqueeNuvioSync").d("push failed: ${e.message}") }
    }

    /** The Marquee server's address: typed here or on a phone (the QR); a Nuvio account keeps it for its other TVs */
    private fun serverDialog() =
        pasteKey("Marquee server", "server_url", "Your Marquee server's address, such as https://my-server.local:8098. Marquee checks that it answers before saving it.",
            phone = "https://my-server.local:8098", saved = { u -> try { NuvioSync.pushServer(u) } catch (err: Exception) { LogFile.failed("account server address save", err) } }) { u ->
            MarqueeServer.test(u, pairing = true)
        }

    /** The Marquee server's token: checked against the server when an address is set; never shown or shared */
    private fun tokenDialog() =
        pasteKey("Server token", "server_token", "Your Marquee server's token: SERVER_TOKEN, or the server-token file in its data folder.",
            phone = "the server's token") { t -> if (MarqueeServer.connected) MarqueeServer.test(MarqueeServer.address, t) else null }

    /** A pasted key: [check] says why it's wrong (null when it's fine); only a good key is saved */
    private fun pasteKey(title: String, pref: String, message: String, phone: String? = null, saved: suspend (String) -> Unit = {}, check: suspend (String) -> String?) {
        val input = EditText(this).apply {
            setText(Prefs.text(pref))
            hint = "Paste here"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        var dialog: AlertDialog? = null
        // a phone can type it instead: the QR opens a page this TV serves while the dialog is open
        val page = phone?.let { hint ->
            PhoneEntry(title, hint) { typed ->
                val key = typed.replace(Regex("""\s"""), "")
                check(key) ?: run {
                    Prefs.setText(pref, key)
                    saved(key)
                    runOnUiThread { dialog?.dismiss(); Toast.makeText(this@SettingsActivity, "$title saved", Toast.LENGTH_SHORT).show(); render() }
                    null
                }
            }
        }
        page?.url?.let { u ->
            if (LogFile.debugLogging) Timber.tag("MarqueeQr").d("qr $u")
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, 0)
                addView(ImageView(this@SettingsActivity).apply { setBackgroundColor(Color.WHITE); val q = dp(6); setPadding(q, q, q, q); setImageBitmap(qrBitmap(u, dp(120))) },
                    LinearLayout.LayoutParams(dp(132), dp(132)))
                addView(android.widget.TextView(this@SettingsActivity).apply { text = "Or scan to type it on your phone"; textSize = 14f; setPadding(dp(16), 0, 0, 0) })
            })
        }
        dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val key = input.text.toString().trim().replace(Regex("""\s"""), "")
                if (key.isEmpty()) return@setPositiveButton
                lifecycleScope.launch {
                    val why = check(key)
                    if (why == null) {
                        Prefs.setText(pref, key)
                        Toast.makeText(this@SettingsActivity, "$title saved", Toast.LENGTH_SHORT).show()
                        launch { saved(key) }
                    } else Toast.makeText(this@SettingsActivity, "$why. Nothing was saved.", Toast.LENGTH_LONG).show()
                    render()
                }
            }
            .setNeutralButton("Remove") { _, _ -> Prefs.setText(pref, ""); render() }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { page?.close() }
            .show()
        dialog!!
            .also { d ->
                // Done on the keyboard saves, as Save does (a full-screen keyboard can hide the buttons)
                input.setOnEditorActionListener { _, action, e ->
                    if (action == EditorInfo.IME_ACTION_DONE || (e?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && e.action == android.view.KeyEvent.ACTION_DOWN)) { d.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.performClick(); true } else false
                }
            }
    }

    private fun embySignOut() {
        AlertDialog.Builder(this)
            .setTitle("Sign out of ${Emby.serverName} on this TV?")
            .setMessage("${Emby.serverName} rows and sources go away until you sign in again.")
            .setPositiveButton("Sign out") { _, _ -> Emby.signOut(); render() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun signOut() {
        AlertDialog.Builder(this)
            .setTitle("Sign out of Stremio on this TV?")
            .setMessage("Your account, add-ons and library stay as they are. You'll sign in again with your phone.")
            .setPositiveButton("Sign out") { _, _ ->
                Api.authKey = null
                if (Extensions.profile == Extensions.STREMIO) Prefs.setText("profile", "")
                Play.library.clear()
                Session.addons = emptyList()
                startActivity(Intent(this, if (BuildConfig.PLAY || Nuvio.signedIn) ProfilePickerActivity::class.java else SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun nuvioSignOut() {
        AlertDialog.Builder(this)
            .setTitle("Sign out of Nuvio on this TV?")
            .setMessage("Your Nuvio account, profiles and add-ons stay as they are. This TV keeps only the Stremio account's profile and add-ons.")
            .setPositiveButton("Sign out") { _, _ ->
                Nuvio.signOut()
                startActivity(Intent(this, if (BuildConfig.PLAY || Api.signedIn) ProfilePickerActivity::class.java else SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        /** Opens Trakt's sign-in code at once (a notice's Reconnect) */
        const val TRAKT_SIGN_IN = "traktSignIn"
        const val TRACKING = "Ratings & tracking"
        private const val COL = 120
        /** An add-on line's number column */
        private const val NUM = 36
        val PAGE_KEYS = listOf("page_movies", "page_shows", "anime", "page_library")
    }
}
