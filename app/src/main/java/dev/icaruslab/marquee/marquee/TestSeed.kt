package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import timber.log.Timber

/**
 * Debug builds only (tools/screens/tests/home-live.sh): seeds Home with a Continue watching row (the
 * preview library) and a small channel playlist with recently watched channels, on main's code as well as
 * this change's, so the test runs the same on both. Uses only Prefs and the playlist file the app keeps.
 * Every value is kept on this TV only (setTextQuiet): a seed never reaches the server's household settings.
 */
object TestSeed {
    /** The library Api.library() answers with in the debug preview (signed out); empty when none was seeded */
    fun library(): List<JSONObject> = Prefs.text("test_library").takeIf { it.isNotEmpty() }?.let { JSONArray(it).objects() }.orEmpty()

    /** "testSlowMs": the preview library answers this much later, so a page's loading moment can be seen */
    suspend fun slow() { Prefs.text("test_slow").toLongOrNull()?.takeIf { it > 0 }?.let { kotlinx.coroutines.delay(it) } }

    fun apply(ctx: Context, i: Intent) {
        // "testDebugLogging" (true/false): the Settings > Debug logging switch, set from a test (check C7)
        if (i.hasExtra("testDebugLogging")) LogFile.debugLogging = i.getBooleanExtra("testDebugLogging", false)
        // "testDebugLine": one debug-level line, which the log keeps only while Debug logging is on (check C7)
        if (i.getBooleanExtra("testDebugLine", false)) Timber.tag("MarqueeLog").d("debug probe")
        // "testLogFill": this many MB of log lines, from a background thread (the persistent log's rotation, check C3)
        i.getIntExtra("testLogFill", 0).takeIf { it > 0 }?.let { mb ->
            Thread({
                val pad = "x".repeat(200)
                var n = 0
                var bytes = 0L
                while (bytes < mb * 1024L * 1024L) {
                    repeat(500) { Timber.tag("MarqueeLog").i("fill ${n++} $pad"); bytes += 290 }
                    Thread.sleep(20) // so the writer thread keeps up (a full queue drops lines)
                }
                Timber.tag("MarqueeLog").i("fill done $n")
            }, "testLogFill").start()
        }
        // "testCrash": an uncaught exception on the main thread, for the crash line in the log (check C4)
        if (i.getBooleanExtra("testCrash", false)) android.os.Handler(android.os.Looper.getMainLooper()).post { throw RuntimeException("marquee test crash") }
        // "testJellyfin": a stand-in Jellyfin's address, signed in as a test user ("" signs out) (tools/screens/tests/home-hub.sh)
        i.getStringExtra("testJellyfin")?.let { base ->
            for ((k, v) in listOf("emby_server" to base, "emby_token" to if (base.isEmpty()) "" else "tok", "emby_user_id" to if (base.isEmpty()) "" else "u1",
                "emby_user_name" to "test", "emby_kind" to "jellyfin")) Prefs.setTextQuiet(k, v)
        }
        // "testCatalogDisplay": "ranked=<catalog name>,tiles=<catalog name>"
        i.getStringExtra("testCatalogDisplay")?.let { Prefs.setTextQuiet("test_catalog_display", it) }
        if (i.hasExtra("testSlowMs")) Prefs.setTextQuiet("test_slow", i.getIntExtra("testSlowMs", 0).toString())
        // "testPeopleMs": Search's people answer comes this much later (tools/screens/tests/search-cue.sh)
        if (i.hasExtra("testTmdbSample")) Prefs.setTextQuiet("test_tmdb_sample", if (i.getBooleanExtra("testTmdbSample", false)) "1" else "")
        if (i.hasExtra("testPeopleMs")) Prefs.setTextQuiet("test_people_ms", i.getIntExtra("testPeopleMs", 0).toString())
        // "testLibrary": two titles part-way through, so Home has a Continue watching row
        // "testShowType": the kind the show's entry was written with (tools/screens/tests/cw-show.sh: not "series")
        if (i.hasExtra("testLibrary")) Prefs.setTextQuiet("test_library", JSONArray()
            .put(entry("tt0903747", i.getStringExtra("testShowType") ?: "series", "Breaking Bad", "tt0903747:1:2", "2026-11-30T10:00:00.000Z"))
            .put(entry("tt0111161", "movie", "The Shawshank Redemption", "tt0111161", "2026-11-29T10:00:00.000Z"))
            .toString())
        // "testWatchlist": two films on My List, nothing in progress (tools/screens/tests/poster-cards.sh)
        if (i.hasExtra("testWatchlist")) Prefs.setTextQuiet("test_library", JSONArray()
            .put(JSONObject().put("_id", "tt30144839").put("type", "movie").put("name", "Film In Cinemas").put("poster", "").put("removed", false).put("temp", false).put("_mtime", "2026-11-30T10:00:00.000Z"))
            .put(JSONObject().put("_id", "tt26581740").put("type", "movie").put("name", "Film Streaming").put("poster", "").put("removed", false).put("temp", false).put("_mtime", "2026-11-29T10:00:00.000Z"))
            .toString())
        // "testMyList": "films,shows" on My List, named Film 1.. and Show 1.., newest first (tools/screens/tests/my-list-grid.sh)
        i.getStringExtra("testMyList")?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.size == 2 }?.let { (films, shows) ->
            val list = JSONArray()
            // each one a minute older than the one before, so the list keeps this order
            fun put(type: String, name: String, id: String) = list.put(JSONObject().put("_id", id).put("type", type).put("name", name).put("poster", "")
                .put("removed", false).put("temp", false).put("_mtime", "2026-11-28T10:%02d:00.000Z".format(59 - list.length())))
            for (n in 1..films) put("movie", "Film $n", "tt91%05d".format(n))
            for (n in 1..shows) put("series", "Show $n", "tt92%05d".format(n))
            Prefs.setTextQuiet("test_library", list.toString())
        }
        // "testMyListIds": real titles on My List, "type:id:name" comma-separated, newest first, with their real posters
        // (tools/screens/tests/poster-holds.sh)
        i.getStringExtra("testMyListIds")?.let { all -> // why: debug builds only (BuildConfig.DEBUG gate), seeds tools/screens/tests/poster-holds.sh
            val list = JSONArray()
            for (t in all.split(',')) {
                val (type, id, name) = t.split(':', limit = 3).takeIf { it.size == 3 } ?: continue
                val poster = if (id.startsWith("tt")) "https://images.metahub.space/poster/medium/$id/img" else ""
                list.put(JSONObject().put("_id", id).put("type", type).put("name", name).put("poster", poster)
                    .put("removed", false).put("temp", false).put("_mtime", "2026-11-28T10:%02d:00.000Z".format(59 - list.length())))
            }
            Prefs.setTextQuiet("test_library", list.toString()) // why: debug builds only (BuildConfig.DEBUG gate), seeds tools/screens/tests/poster-holds.sh
        }
        // "testLive": a base URL serving test.mp4 and logo.png; four channels, three of them watched (C3 newest)
        i.getStringExtra("testLive")?.let { base ->
            val m3u = StringBuilder("#EXTM3U\n")
            // "testLiveFile": each channel's address under base, {n} = its number (default test.mp4); "a|b|c" gives each channel
            // those sources, in that order (tools/screens/tests/live-probe.sh); "testLiveLast": the channel to open on
            val file = i.getStringExtra("testLiveFile") ?: "test.mp4"
            for (n in 1..4) for (f in file.split('|')) m3u.append("#EXTINF:-1 tvg-id=\"c$n\" tvg-logo=\"$base/logo.png\" group-title=\"US News\",Channel $n\n$base/${f.replace("{n}", "$n")}\n")
            File(ctx.filesDir, "live-playlist.m3u").writeText(m3u.toString())
            Prefs.setTextQuiet("live_playlist", "$base/playlist.m3u")
            // the guide, when the stand-in serves one (tools/screens/tests/live-redesign.sh)
            Prefs.setTextQuiet("live_epg", "$base/epg.xml.gz")
            // recent channels, newest first, into the app's store
            Store.clearLiveRecent()
            val now = System.currentTimeMillis()
            (i.getStringExtra("testLiveRecent") ?: "US News|c3\nUS News|c1\nUS News|c2").split('\n', ',').filter { it.isNotEmpty() }
                .forEachIndexed { n, id -> Store.putLiveRecent(id, now - n) }
            i.getStringExtra("testLiveLast")?.let { Live.lastId = it }
            // "testLiveFav": channel ids to mark as favourites (kept on the TV only, never synced)
            i.getStringExtra("testLiveFav")?.split(',')?.filter { it.isNotEmpty() }?.forEach { Store.setLiveFav(it, true) }
        }
    }

    private fun entry(id: String, type: String, name: String, video: String, last: String) = JSONObject()
        .put("_id", id).put("type", type).put("name", name).put("poster", "").put("removed", false).put("temp", false)
        .put("_mtime", last)
        .put("state", JSONObject().put("timeOffset", 600_000).put("duration", 3_000_000).put("lastWatched", last).put("video_id", video))
}
