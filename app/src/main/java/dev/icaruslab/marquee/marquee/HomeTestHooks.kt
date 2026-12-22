package dev.icaruslab.marquee.marquee

import android.content.Intent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import timber.log.Timber

/**
 * Debug builds only, for tools/screens/playback.sh on the emulator: "testPlay" (a video URL) plays it
 * through Play.start as Breaking Bad S1 E"testEp", resuming where WatchState says; "testOpen" opens the
 * show page. Every way playback ends can then be checked against what was kept.
 */
internal fun HomeActivity.testHook(i: Intent) {
    // "testLibrary", "testLive": a Continue watching row and recently watched channels (tools/screens/tests/home-live.sh)
    TestSeed.apply(this, i)
    // "testLiveOpen": opens Live TV on the seeded playlist (tools/screens/tests/live-unload.sh)
    if (i.getBooleanExtra("testLiveOpen", false)) Live.open(this)
    // "testQuickRows": the Hold OK menu with this many stand-in rows, to check it scrolls (tools/screens/tests/pane-scroll.sh)
    i.getIntExtra("testQuickRows", 0).takeIf { it > 0 }?.let { n -> window.decorView.postDelayed({
        QuickMenu.menu(this, window.decorView, (1..n).map { k -> QuickMenu.Entry(dev.icaruslab.marquee.R.drawable.ic_mq_play, "Row $k") {} }) }, 1500) }
    // "testNewTv": this TV forgets the household's Trakt app, profiles, sign-ins and DOWN marks, as a new TV (keeps the server address)
    if (i.getBooleanExtra("testNewTv", false)) Store.clearForNewTv()
    if (i.getBooleanExtra("testNewTv", false)) Prefs.removeWhere { k -> k in setOf("trakt_client_id", "trakt_client_secret", "profile_main_name", "profiles",
        "household_at", "household_server", "profile", "trakt_queue", "dead_sources", "interrupted_play") || k.startsWith("watch_spots") || k.startsWith("watched_eps") || k.startsWith("thumbs") || k.startsWith("trakt_token:") || k.startsWith("trakt_avatar:") || k.startsWith("profile_label:") || k.startsWith("trakt_watched") }
    // "testServer": the Marquee server address, to check the Trakt send queue against a stand-in server
    i.getStringExtra("testServer")?.let { Prefs.setText("server_url", it) }
    // "testServerToken": the server's token, for a stand-in server that asks for one (tools/screens/tests/unmapped-menu.sh)
    i.getStringExtra("testServerToken")?.let { Prefs.setText("server_token", it) }
    // "testTrakt": a stand-in Trakt API (tools/screens/tests/trakt-app.sh); "testTraktId"/"testTraktSecret": the Trakt app's keys,
    // which a debug build can take over adb (a release build takes them only in Settings)
    i.getStringExtra("testTrakt")?.let { Prefs.setText("test_trakt_api", it) }
    if (i.hasExtra("testTraktId")) Trakt.setApp(i.getStringExtra("testTraktId").orEmpty(), i.getStringExtra("testTraktSecret").orEmpty())
    // "testListAdd" / "testListRemove": an IMDb id put on or taken off My List, wherever it lives for the profile (home-hub.sh C6-C8)
    for ((k, on) in listOf("testListAdd" to true, "testListRemove" to false)) i.getStringExtra(k)?.let { id ->
        Play.setWatchlist(Item(id, "movie", "Test film", "", "", "", ""), on) { ok -> Timber.tag("MarqueeHome").i("my list ${if (on) "add" else "remove"} $id via ${Play.listSource}: $ok") }
    }
    // "testSpot": "id:video:positionMs:durationMs", a spot kept as the player keeps it, for the profile's Nuvio progress (home-hub.sh C19)
    i.getStringExtra("testSpot")?.split(':')?.takeIf { it.size >= 4 }?.let { p ->
        val video = p.subList(1, p.size - 2).joinToString(":")
        val entry = JSONObject().put("_id", p[0]).put("type", if (video.contains(':')) "series" else "movie")
            .put("state", JSONObject().put("timeOffset", p[p.size - 2].toLong()).put("duration", p.last().toLong()).put("video_id", video))
        Play.toNuvio(entry)
    }
    // "testSeen": video ids marked watched on this TV, comma-separated ("tt…" or "tt…:season:episode"); "testPart": "id:percent",
    // a film stopped part-way on this TV (tools/screens/tests/poster-holds.sh)
    i.getStringExtra("testSeen")?.split(',')?.filter { it.isNotBlank() }?.forEach { WatchState.markHere(it.trim()) } // why: debug builds only (BuildConfig.DEBUG gate), seeds tools/screens/tests/poster-holds.sh
    i.getStringExtra("testPart")?.split(':')?.takeIf { it.size == 2 }?.let { (id, pct) -> // why: debug builds only (BuildConfig.DEBUG gate), seeds tools/screens/tests/poster-holds.sh
        Store.putSpot(Extensions.profile, id, WatchState.Spot(pct.toFloat() / 100f, 0, 0, System.currentTimeMillis()))
    }
    // "testTmdbKey": a TMDB key, so a debug build without one shows the TMDB rows (tools/screens/tests/settings-rework.sh)
    i.getStringExtra("testTmdbKey")?.let { Prefs.setText("tmdb_key", it) }
    // "testTraktSignIn": the current profile signs in by device code (the stand-in takes the code at once)
    if (i.getBooleanExtra("testTraktSignIn", false)) lifecycleScope.launch {
        val c = Trakt.startSignIn() ?: run { Timber.tag("MarqueeTrakt").i("sign-in: no code"); return@launch }
        repeat(10) { kotlinx.coroutines.delay(c.intervalS * 1000L); if (Trakt.pollSignIn(c) == "done") { Timber.tag("MarqueeTrakt").i("signed in: ${Extensions.profileLabel(Extensions.profile)} as ${Trakt.userName}"); return@launch } }
    }
    // "testMark": a film marked watched, put on the watchlist and given thumbs up, as the current profile (trakt-app.sh T7)
    if (i.hasExtra("testMark")) Item("tt0111161", "movie", "Test film", "", "", "", "").let { f -> Trakt.watched(f, f.id); Trakt.setWatchlist(f, true); Trakt.setThumb(f, "up") }
    // "testResumeAt": reads the watch state again, then logs where that episode would resume for the current profile (trakt-sync.sh H1, H2)
    i.getStringExtra("testResumeAt")?.let { vid -> lifecycleScope.launch {
        WatchState.refresh()
        val s = WatchState.spotFor(vid, "")
        Timber.tag("MarqueeTrakt").i("resume ${Extensions.profileLabel(Extensions.profile)} $vid ms=${s?.ms ?: 0} pct=${s?.let { "%.2f".format(it.pct * 100) } ?: "0"}")
    } }
    // "testSources": a base URL whose test.mp4 the title page offers as two test sources
    i.getStringExtra("testSources")?.let { Prefs.setText("test_sources", it); Prefs.setText("test_order", i.getStringExtra("testOrder").orEmpty()) }
    // "testReset": no dead sources and no remembered source (tools/playback/fallback.sh starts each case clean)
    if (i.hasExtra("testReset")) { DeadSources.reset(); Prefs.setText("last_source:tt0903747:1:1", ""); Prefs.setText("test_dead_after", "") }
    // "testDeadAfterMs": how long the first source tried waits for its first picture before it counts as dead (20 s without it)
    if (i.hasExtra("testDeadAfterMs")) Prefs.setText("test_dead_after", i.getIntExtra("testDeadAfterMs", 0).toString())
    // "testAddons": stand-in add-ons and their sources, the first answering 6 s late (tools/screens/tests/addon-order.sh);
    // starts on the default order
    if (i.hasExtra("testAddonsMany")) Prefs.setOn("test_addons_many", i.getBooleanExtra("testAddonsMany", false))
    if (i.hasExtra("testAddons")) { Prefs.setOn("test_addons", i.getBooleanExtra("testAddons", false)); Prefs.setText("addon_order", "") }
    // "testAddonsEmpty": Add-on A's stand-in answers with no sources (tools/screens/tests/autoplay-first.sh)
    // "testDaily": the daily-show stand-in add-on (tools/screens/tests/daily-show.sh): "1" filtered, "raw" not, "" off
    if (i.hasExtra("testDaily")) Prefs.setText("test_daily", i.getStringExtra("testDaily").orEmpty())
    // "testNoRuntime": a stand-in source base URL; a title then lists two cards with no length of their own (tools/screens/tests/file-runs.sh); "" off
    if (i.hasExtra("testNoRuntime")) Prefs.setText("test_no_runtime", i.getStringExtra("testNoRuntime").orEmpty())
    if (i.hasExtra("testAddonsEmpty")) Prefs.setOn("test_addons_empty", i.getBooleanExtra("testAddonsEmpty", false))
    // "testProviders": stand-in sources from three add-ons (tools/screens/tests/providers.sh), "1" with
    // a Jellyfin copy, "2" without, "" off; "testDead": source keys marked DOWN; "testPick": the From filter's ticked chips
    if (i.hasExtra("testProviders")) { Prefs.setText("test_providers", i.getStringExtra("testProviders").orEmpty()); DeadSources.reset() }
    // "testDownloadSentMs": how long a download sent from this TV is remembered while the server doesn't list it (30 min without it)
    if (dev.icaruslab.marquee.BuildConfig.DEBUG && i.hasExtra("testDownloadSentMs")) Downloads.sentFor = i.getLongExtra("testDownloadSentMs", 30 * 60_000L)
    i.getStringExtra("testDead")?.split(',')?.filter { it.isNotEmpty() }?.forEach { DeadSources.mark(it) }
    // "testPickTitle": whose From filter testPick sets (the test film tt0111161 when not given)
    i.getStringExtra("testPick")?.let { TitleFilters.set(i.getStringExtra("testPickTitle") ?: "tt0111161", "From", it.split(',').filter { c -> c.isNotEmpty() }.toSet()) }
    // "testExtensions": the extensions turned on, "id=Name,..." ("" none); "testProfile": this TV's profile (tools/screens/tests/extensions.sh)
    i.getStringExtra("testExtensions")?.let { Prefs.setSet("extensions_on", it.split(',').filter { p -> p.contains('=') }.toSet()) }
    i.getStringExtra("testProfile")?.let { Prefs.setText("profile", it) }
    // "testProfiles": profiles left on this TV by an older version, "a,b" ("" none); they are never shown (tools/screens/tests/accounts.sh P5)
    i.getStringExtra("testProfiles")?.let { Prefs.setSet("profiles", it.split(',').filter { p -> p.isNotEmpty() }.toSet()) }
    // "testMainName": the main profile's name on screen ("" shows Main)
    i.getStringExtra("testMainName")?.let { Prefs.setText("profile_main_name", it) }
    // "testNuvio": a stand-in Nuvio discovery file ("" Nuvio's own), forgetting any Nuvio sign-in first; "testNuvioLogin": opens the Nuvio sign-in;
    // "testNuvioSignOut": signs this TV out of Nuvio as Settings does (tools/screens/tests/nuvio-account.sh)
    // "testStremio": a stand-in Stremio API, signed in with a test key ("" signs out of it) (tools/screens/tests/accounts.sh)
    i.getStringExtra("testStremio")?.let { Prefs.setText("test_stremio", it); Api.authKey = if (it.isEmpty()) null else "test-key"; Session.addons = emptyList() }
    i.getStringExtra("testNuvio")?.let { Nuvio.signOut(); Prefs.setText("nuvio_backend", ""); Prefs.setText("nuvio_anon", ""); Prefs.setText("test_nuvio", it) }
    if (i.hasExtra("testNuvioSignOut")) Nuvio.signOut()
    // "testJellyfinReset": this TV forgets its Jellyfin sign-in and Marquee server address, as a new TV (tools/screens/tests/qr-signin.sh)
    if (i.hasExtra("testJellyfinReset")) { Emby.signOut(); Prefs.setText("emby_declined", ""); Prefs.setText("server_url", "") }
    if (i.hasExtra("testNuvioLogin")) startActivity(Intent(this, NuvioLoginActivity::class.java))
    // sports-playback.sh: "testFollow" (game ids) follows them,
    // "testSportsGame" plays that game like a channel once the live games are in
    i.getStringExtra("testFollow")?.split(',')?.filter { it.isNotBlank() }?.forEach { Sports.setFollowing(it, true) }
    i.getStringExtra("testSportsGame")?.let { id -> lifecycleScope.launch {
        repeat(60) { if (Sports.liveGames().any { it.first.id == id }) { SportsLive.open(this@testHook, id); return@launch }; kotlinx.coroutines.delay(500) }
    } }
    // "testSettings": opens Settings
    // "testSignedOut": what a signed-out launch opens (debug builds otherwise show the preview) (tools/screens/tests/accounts.sh P1)
    if (i.hasExtra("testSignedOut")) { signIn(); return }
    if (i.hasExtra("testSettings")) startActivity(Intent(this, SettingsActivity::class.java).apply { i.extras?.let { putExtras(it) } })
    val show = Item("tt0903747", "series", "Breaking Bad", "", "", "", "")
    i.getStringExtra("testPlay")?.let { url ->
        val vid = "tt0903747:1:${i.getIntExtra("testEp", 1)}"
        val src = Source(Addon("http://10.0.2.2:8096/manifest.json", JSONObject().put("id", "test").put("name", "Test")),
            JSONObject().put("url", url).put("name", "Test 1080p").put("title", i.getStringExtra("testFile") ?: "test.1080p.mp4"))
        lifecycleScope.launch { Play.start(this@testHook, show, vid, "S1 E${i.getIntExtra("testEp", 1)}", src, emptyList(), i.getLongExtra("testFrom", WatchState.ms(vid)),
            // "testNext": the episode after it, so finishing it can be checked (tools/screens/tests/watch-next.sh)
            if (i.hasExtra("testNext")) Play.Next("tt0903747:1:${i.getIntExtra("testEp", 1) + 1}", "S1 E${i.getIntExtra("testEp", 1) + 1}", "") else null) }
    }
    if (i.hasExtra("testOpen")) Session.open(this, show)
    // "testTitle": "play" or "open" the page of S1 E1 with the test sources (the page plays them as it would, with its fallback order)
    i.getStringExtra("testTitle")?.let { Session.open(this, show.copy(videoId = "tt0903747:1:1"), autoplay = it == "play") }
    // "testMovie": a film id, played (from "testFrom") as a film instead of the episode
    i.getStringExtra("testMovie")?.let { id ->
        val film = Item(id, "movie", "Test film", "", "", "", "")
        val src = Source(Addon("http://10.0.2.2:8096/manifest.json", JSONObject().put("id", "test").put("name", "Test")),
            JSONObject().put("url", i.getStringExtra("testMovieUrl").orEmpty()).put("name", "Test 1080p").put("title", "test.1080p.mp4"))
        lifecycleScope.launch { Play.start(this@testHook, film, id, "", src, emptyList(), i.getLongExtra("testFrom", 0)) }
    }
}
