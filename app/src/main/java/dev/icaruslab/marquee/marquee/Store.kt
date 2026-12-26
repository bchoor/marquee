package dev.icaruslab.marquee.marquee

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Looper
import android.os.SystemClock
import dev.icaruslab.marquee.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * What playing leaves behind, in a SQLite database on the TV:
 * watch spots, watched marks, the send queue (Trakt, and watched marks for the account), the TV's Continue watching cards and dead sources.
 *
 * Each change is one row written (insert, update or delete by its key, a film or episode's "tt…" id), never the whole
 * list rewritten. The rows are read once into memory when the app starts, off the main thread, so a page asks memory
 * and never the disk; every write goes to the database on one background thread ("marquee-store"), in order.
 * Android's own SQLite, no library. An older build's settings (one JSON text per list) are moved in on first start.
 */
object Store {
    private const val TAG = "MarqueeStore"
    /** The most spots kept per profile; the oldest go first */
    const val MAX_SPOTS = 400
    /** The most Trakt sends kept waiting */
    const val MAX_QUEUE = 100

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "marquee-store") }
    private val ready = CountDownLatch(1)
    private var db: SQLiteDatabase? = null

    /** Spots by profile ("" the main one), then by "id" or "id#CUT" */
    private val spots = ConcurrentHashMap<String, ConcurrentHashMap<String, WatchState.Spot>>()
    /** Watched marks by profile and kind ("mine": marked on this TV, "trakt": what Trakt said last) */
    private val marks = ConcurrentHashMap<String, Set<String>>()
    /** Trakt sends waiting, oldest first: row number and the send */
    private val queue = ArrayList<Pair<Long, JSONObject>>()
    private var queueNext = 1L
    /** Continue watching cards by title: the provider's program id and the video it shows */
    private val cards = ConcurrentHashMap<String, Pair<Long, String>>()
    /** Dead sources by source key: when marked */
    private val dead = ConcurrentHashMap<String, Long>()
    /** Live TV subtitles by channel id: on or off as last picked */
    private val liveSubs = ConcurrentHashMap<String, Boolean>()
    /** Live TV playlists: switched off (by playlist name) and added ones (name to address), the maintainer 2026-12-03 */
    private val liveOff: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val liveAdded = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
    /** Live TV favourite and recent channels by channel id: when added or last watched */
    private val liveFav = ConcurrentHashMap<String, Long>()
    private val liveRecent = ConcurrentHashMap<String, Long>()
    /** Live TV's own options (the right pane's "Always show subtitles") */
    private val liveOption = ConcurrentHashMap<String, String>()

    private class Helper(context: Context) : SQLiteOpenHelper(context, "marquee.db", null, 3) {
        init { setWriteAheadLoggingEnabled(false) }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE spots (profile TEXT NOT NULL, key TEXT NOT NULL, p REAL NOT NULL, ms INTEGER NOT NULL, d INTEGER NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (profile, key))")
            db.execSQL("CREATE TABLE marks (profile TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, PRIMARY KEY (profile, kind, id))")
            db.execSQL("CREATE TABLE trakt_queue (n INTEGER PRIMARY KEY, job TEXT NOT NULL)")
            db.execSQL("CREATE TABLE watch_next (title TEXT PRIMARY KEY, program INTEGER NOT NULL, video TEXT NOT NULL)")
            db.execSQL("CREATE TABLE dead_sources (key TEXT PRIMARY KEY, at INTEGER NOT NULL)")
            onUpgrade(db, 1, 3)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) db.execSQL("CREATE TABLE live_subs (channel TEXT PRIMARY KEY, shown INTEGER NOT NULL)")
            if (oldVersion < 3) {
                db.execSQL("CREATE TABLE live_playlists (name TEXT PRIMARY KEY, url TEXT NOT NULL, off INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE live_fav (channel TEXT PRIMARY KEY, at INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE live_recent (channel TEXT PRIMARY KEY, at INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE live_option (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            }
        }
    }

    /** Opens the database, moves an older build's lists in, and reads every row into memory, all on the writer thread */
    fun init(context: Context) {
        if (ready.count == 0L || started) return
        started = true
        val app = context.applicationContext
        writer.execute {
            try {
                val d = Helper(app).writableDatabase
                db = d
                migrate(d)
                load(d)
            } catch (t: Throwable) {
                Timber.tag(TAG).w("open failed: $t")
            } finally { ready.countDown() }
        }
    }
    @Volatile private var started = false

    /** Waits for the rows to be read (they are long before any page needs them: the splash holds for seconds) */
    private fun loaded() {
        if (ready.count == 0L) return
        val t = SystemClock.uptimeMillis()
        ready.await(5, TimeUnit.SECONDS)
        if (LogFile.debugLogging && Looper.myLooper() == Looper.getMainLooper()) Timber.tag(TAG).d("main waited ${SystemClock.uptimeMillis() - t} ms for the store")
    }

    /** One write, on the writer thread, after every write asked before it */
    private fun write(what: String, work: (SQLiteDatabase) -> Unit) {
        writer.execute {
            val d = db ?: return@execute
            try {
                work(d)
                if (LogFile.debugLogging) Timber.tag(TAG).d("write $what on ${Thread.currentThread().name}")
            } catch (t: Throwable) { Timber.tag(TAG).w("write $what failed: $t") }
        }
    }

    private fun load(d: SQLiteDatabase) {
        d.rawQuery("SELECT profile, key, p, ms, d, at FROM spots", null).use { c ->
            while (c.moveToNext()) spots.getOrPut(c.getString(0)) { ConcurrentHashMap() }[c.getString(1)] =
                WatchState.Spot(c.getFloat(2), c.getLong(3), c.getLong(4), c.getLong(5))
        }
        val m = HashMap<String, MutableSet<String>>()
        d.rawQuery("SELECT profile, kind, id FROM marks", null).use { c ->
            while (c.moveToNext()) m.getOrPut(markKey(c.getString(0), c.getString(1))) { HashSet() } += c.getString(2)
        }
        m.forEach { (k, v) -> marks[k] = v }
        synchronized(queue) {
            d.rawQuery("SELECT n, job FROM trakt_queue ORDER BY n", null).use { c ->
                while (c.moveToNext()) try { queue += c.getLong(0) to JSONObject(c.getString(1)) } catch (err: Exception) { LogFile.failed("Store.load", err) } // why: an unreadable queued item is dropped; the rest still go
            }
            queueNext = (queue.lastOrNull()?.first ?: 0L) + 1
        }
        d.rawQuery("SELECT title, program, video FROM watch_next", null).use { c ->
            while (c.moveToNext()) cards[c.getString(0)] = c.getLong(1) to c.getString(2)
        }
        d.rawQuery("SELECT key, at FROM dead_sources", null).use { c ->
            while (c.moveToNext()) dead[c.getString(0)] = c.getLong(1)
        }
        d.rawQuery("SELECT channel, shown FROM live_subs", null).use { c ->
            while (c.moveToNext()) liveSubs[c.getString(0)] = c.getInt(1) != 0
        }
        d.rawQuery("SELECT name, url, off FROM live_playlists ORDER BY rowid", null).use { c ->
            while (c.moveToNext()) { if (c.getString(1).isNotEmpty()) liveAdded[c.getString(0)] = c.getString(1); if (c.getInt(2) != 0) liveOff += c.getString(0) }
        }
        d.rawQuery("SELECT channel, at FROM live_fav", null).use { c -> while (c.moveToNext()) liveFav[c.getString(0)] = c.getLong(1) }
        d.rawQuery("SELECT channel, at FROM live_recent", null).use { c -> while (c.moveToNext()) liveRecent[c.getString(0)] = c.getLong(1) }
        d.rawQuery("SELECT key, value FROM live_option", null).use { c -> while (c.moveToNext()) liveOption[c.getString(0)] = c.getString(1) }
        if (LogFile.debugLogging) Timber.tag(TAG).d("loaded spots ${spots.values.sumOf { it.size }}, marks ${marks.values.sumOf { it.size }}, " +
            "queue ${queue.size}, cards ${cards.size}, dead ${dead.size}")
    }

    // ---- Watch spots ----

    /** The profile's spots, by "id" or "id#CUT" */
    fun spots(profile: String): Map<String, WatchState.Spot> { loaded(); return spots[profile] ?: emptyMap() }

    fun putSpot(profile: String, key: String, s: WatchState.Spot) {
        loaded()
        val mine = spots.getOrPut(profile) { ConcurrentHashMap() }
        mine[key] = s
        val old = if (mine.size > MAX_SPOTS) mine.entries.sortedBy { it.value.at }.take(mine.size - MAX_SPOTS).map { it.key } else emptyList()
        old.forEach { mine.remove(it) }
        write("spot $key") { d ->
            d.insertWithOnConflict("spots", null, ContentValues().apply {
                put("profile", profile); put("key", key); put("p", s.pct); put("ms", s.ms); put("d", s.durationMs); put("at", s.at)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            old.forEach { d.delete("spots", "profile = ? AND key = ?", arrayOf(profile, it)) }
        }
    }

    fun removeSpots(profile: String, keys: Collection<String>) {
        if (keys.isEmpty()) return
        loaded()
        val mine = spots[profile] ?: return
        val gone = keys.filter { mine.remove(it) != null }
        if (gone.isEmpty()) return
        write("spot removed ${gone.joinToString(",")}") { d -> gone.forEach { d.delete("spots", "profile = ? AND key = ?", arrayOf(profile, it)) } }
    }

    // ---- Watched marks ----

    private fun markKey(profile: String, kind: String) = "$kind\u0000$profile"

    fun marks(profile: String, kind: String): Set<String> { loaded(); return marks[markKey(profile, kind)] ?: emptySet() }

    /** The marks of [profile] and [kind] become [now]: only the ids added or taken off are written */
    fun setMarks(profile: String, kind: String, now: Set<String>) {
        loaded()
        val k = markKey(profile, kind)
        val added: List<String>
        val gone: List<String>
        synchronized(marks) {
            val was = marks[k] ?: emptySet()
            added = (now - was).toList(); gone = (was - now).toList()
            if (added.isEmpty() && gone.isEmpty()) return
            marks[k] = now.toSet()
        }
        write("marks $kind +${added.size} -${gone.size}") { d ->
            d.beginTransaction()
            try {
                added.forEach { id -> d.insertWithOnConflict("marks", null, ContentValues().apply { put("profile", profile); put("kind", kind); put("id", id) }, SQLiteDatabase.CONFLICT_IGNORE) }
                gone.forEach { id -> d.delete("marks", "profile = ? AND kind = ? AND id = ?", arrayOf(profile, kind, id)) }
                d.setTransactionSuccessful()
            } finally { d.endTransaction() }
        }
    }
    fun addMark(profile: String, kind: String, id: String) = synchronized(marks) { setMarks(profile, kind, marks(profile, kind) + id) }
    fun removeMark(profile: String, kind: String, id: String) = synchronized(marks) { setMarks(profile, kind, marks(profile, kind) - id) }

    // ---- Trakt send queue ----

    /** Adds a send at the end (the newest [MAX_QUEUE] are kept) */
    fun queueAdd(job: JSONObject) {
        loaded()
        val n: Long
        val drop: List<Long>
        synchronized(queue) {
            n = queueNext++
            queue += n to job
            drop = if (queue.size > MAX_QUEUE) queue.take(queue.size - MAX_QUEUE).map { it.first } else emptyList()
            queue.removeAll { it.first in drop }
        }
        val text = job.toString()
        write("queue add $n") { d ->
            d.insertWithOnConflict("trakt_queue", null, ContentValues().apply { put("n", n); put("job", text) }, SQLiteDatabase.CONFLICT_REPLACE)
            drop.forEach { d.delete("trakt_queue", "n = ?", arrayOf(it.toString())) }
        }
    }

    /** The oldest send waiting that [which] takes, with its row number, or null */
    fun queueFirst(which: (JSONObject) -> Boolean): Pair<Long, JSONObject>? { loaded(); return synchronized(queue) { queue.firstOrNull { which(it.second) } } }

    /**
     * That send is done with. Called by the sender (never the main thread), it waits until the row is gone from the
     * database: a send Trakt took must not stay on disk, or the app stopped just then would send it again on its next start.
     */
    fun queueDone(n: Long) {
        loaded()
        synchronized(queue) { queue.removeAll { it.first == n } }
        val gone = CountDownLatch(1)
        write("queue done $n") { d -> d.delete("trakt_queue", "n = ?", arrayOf(n.toString())); gone.countDown() }
        if (Looper.myLooper() != Looper.getMainLooper()) gone.await(2, TimeUnit.SECONDS)
    }

    // ---- Continue watching cards (the TV home screen's Watch Next) ----

    fun cards(): Map<String, Pair<Long, String>> { loaded(); return cards }

    fun putCard(title: String, program: Long, video: String) {
        loaded()
        cards[title] = program to video
        write("card $title") { d -> d.insertWithOnConflict("watch_next", null, ContentValues().apply { put("title", title); put("program", program); put("video", video) }, SQLiteDatabase.CONFLICT_REPLACE) }
    }

    fun removeCard(title: String) {
        loaded()
        if (cards.remove(title) == null) return
        write("card removed $title") { d -> d.delete("watch_next", "title = ?", arrayOf(title)) }
    }

    // ---- Dead sources ----

    fun dead(): Map<String, Long> { loaded(); return dead }

    /** Whether this Live TV channel starts with subtitles: only when they were turned on for it */
    fun liveSubs(channel: String): Boolean { loaded(); return liveSubs[channel] == true }
    /** On or off as picked for this channel, or null when never picked */
    fun liveSubsPicked(channel: String): Boolean? { loaded(); return liveSubs[channel] }

    /** Subtitles turned on or off on this Live TV channel, from the player's Subtitles menu */
    fun setLiveSubs(channel: String, shown: Boolean) {
        loaded()
        if (liveSubs.put(channel, shown) == shown) return
        write("live subs $channel $shown") { d -> d.insertWithOnConflict("live_subs", null, ContentValues().apply { put("channel", channel); put("shown", if (shown) 1 else 0) }, SQLiteDatabase.CONFLICT_REPLACE) }
    }

    // ---- Live TV: playlists on/off and added, favourite and recent channels, options ----

    private fun writePlaylist(name: String) {
        val url = liveAdded[name].orEmpty(); val off = name in liveOff
        write("live playlist $name") { d ->
            if (url.isEmpty() && !off) d.delete("live_playlists", "name = ?", arrayOf(name))
            else d.insertWithOnConflict("live_playlists", null, ContentValues().apply { put("name", name); put("url", url); put("off", if (off) 1 else 0) }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }
    fun liveOff(): Set<String> { loaded(); return liveOff }
    fun setLiveOn(playlist: String, on: Boolean) {
        loaded()
        if (if (on) !liveOff.remove(playlist) else !liveOff.add(playlist)) return
        writePlaylist(playlist)
    }
    /** Playlists added in Live TV's right pane: name to M3U address, oldest first */
    fun liveAdded(): Map<String, String> { loaded(); return synchronized(liveAdded) { LinkedHashMap(liveAdded) } }
    fun addLivePlaylist(name: String, url: String) { loaded(); liveAdded[name] = url; writePlaylist(name) }

    fun liveFav(): Map<String, Long> { loaded(); return liveFav }
    fun setLiveFav(channel: String, on: Boolean) {
        loaded()
        if (on) { val at = System.currentTimeMillis(); liveFav[channel] = at; write("live fav $channel") { d -> d.insertWithOnConflict("live_fav", null, ContentValues().apply { put("channel", channel); put("at", at) }, SQLiteDatabase.CONFLICT_REPLACE) } }
        else if (liveFav.remove(channel) != null) write("live fav removed $channel") { d -> d.delete("live_fav", "channel = ?", arrayOf(channel)) }
    }

    /** The most recent channels kept */
    const val MAX_RECENT = 12
    fun liveRecent(): Map<String, Long> { loaded(); return liveRecent }
    /** A channel watched now: it goes first, the oldest past [MAX_RECENT] go */
    fun putLiveRecent(channel: String, at: Long = System.currentTimeMillis()): List<String> {
        loaded()
        liveRecent[channel] = at
        val old = if (liveRecent.size > MAX_RECENT) liveRecent.entries.sortedBy { it.value }.take(liveRecent.size - MAX_RECENT).map { it.key } else emptyList()
        old.forEach { liveRecent.remove(it) }
        write("live recent $channel") { d ->
            d.insertWithOnConflict("live_recent", null, ContentValues().apply { put("channel", channel); put("at", at) }, SQLiteDatabase.CONFLICT_REPLACE)
            old.forEach { d.delete("live_recent", "channel = ?", arrayOf(it)) }
        }
        return old
    }

    /**
     * The server's favourite and recent channels for this profile (PrefsSync), in place of this TV's;
     * true when they differ. Recents past [MAX_RECENT] are left out.
     */
    fun replaceLive(fav: Map<String, Long>, recent: Map<String, Long>): Boolean {
        loaded()
        val rec = recent.entries.sortedByDescending { it.value }.take(MAX_RECENT).associate { it.key to it.value }
        if (fav == HashMap(liveFav) && rec == HashMap(liveRecent)) return false
        liveFav.clear(); liveFav.putAll(fav); liveRecent.clear(); liveRecent.putAll(rec)
        write("live fav+recent from the server") { d ->
            d.delete("live_fav", null, null); d.delete("live_recent", null, null)
            fav.forEach { (c, at) -> d.insert("live_fav", null, ContentValues().apply { put("channel", c); put("at", at) }) }
            rec.forEach { (c, at) -> d.insert("live_recent", null, ContentValues().apply { put("channel", c); put("at", at) }) }
        }
        return true
    }
    fun clearLiveRecent() { loaded(); liveRecent.clear(); write("live recent cleared") { d -> d.delete("live_recent", null, null) } }

    fun liveOption(key: String): String { loaded(); return liveOption[key].orEmpty() }
    fun setLiveOption(key: String, value: String) {
        loaded()
        if (value.isEmpty()) { if (liveOption.remove(key) != null) write("live option $key") { d -> d.delete("live_option", "key = ?", arrayOf(key)) } }
        else { liveOption[key] = value; write("live option $key") { d -> d.insertWithOnConflict("live_option", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE) } }
    }

    fun putDead(key: String, at: Long) {
        loaded()
        dead[key] = at
        write("dead $key") { d -> d.insertWithOnConflict("dead_sources", null, ContentValues().apply { put("key", key); put("at", at) }, SQLiteDatabase.CONFLICT_REPLACE) }
    }

    fun removeDead(keys: Collection<String>) {
        loaded()
        val gone = keys.filter { dead.remove(it) != null }
        if (gone.isEmpty()) return
        write("dead removed ${gone.size}") { d -> gone.forEach { d.delete("dead_sources", "key = ?", arrayOf(it)) } }
    }

    // ---- Profiles and the debug test hooks ----

    /** A profile renamed or removed ([new] empty): its spots and marks move with it */
    fun moveProfile(old: String, new: String) {
        loaded()
        spots.remove(old)?.let { if (new.isNotEmpty()) spots[new] = it }
        synchronized(marks) {
            listOf("mine", "trakt").forEach { kind -> marks.remove(markKey(old, kind))?.let { if (new.isNotEmpty()) marks[markKey(new, kind)] = it } }
        }
        write("profile moved") { d ->
            if (new.isEmpty()) {
                d.delete("spots", "profile = ?", arrayOf(old)); d.delete("marks", "profile = ?", arrayOf(old))
            } else {
                d.delete("spots", "profile = ?", arrayOf(new)); d.delete("marks", "profile = ?", arrayOf(new))
                d.execSQL("UPDATE spots SET profile = ? WHERE profile = ?", arrayOf(new, old))
                d.execSQL("UPDATE marks SET profile = ? WHERE profile = ?", arrayOf(new, old))
            }
        }
    }

    /** Debug "testNewTv": spots, marks, the Trakt queue and dead sources all go (the TV's own Watch Next cards stay) */
    fun clearForNewTv() {
        loaded()
        spots.clear(); synchronized(marks) { marks.clear() }; synchronized(queue) { queue.clear() }; dead.clear()
        val done = CountDownLatch(1)
        write("cleared") { d -> listOf("spots", "marks", "trakt_queue", "dead_sources").forEach { d.delete(it, null, null) }; done.countDown() }
        // written before the test stops the app
        done.await(2, TimeUnit.SECONDS)
    }

    /** Debug "testReset": no dead sources */
    fun clearDead() = removeDead(dead().keys.toList())

    // ---- An older build's settings, moved in once ----

    private fun migrate(d: SQLiteDatabase) {
        val old = Prefs.keysWhere { k ->
            k == "watch_spots" || k.startsWith("watch_spots:") || k == "watched_eps" || k.startsWith("watched_eps:") ||
                k == "trakt_watched" || k.startsWith("trakt_watched:") || k == "trakt_queue" || k == "watch_next" || k == "dead_sources" ||
                k == "live_recent" || k == "live_last"
        }
        if (old.isEmpty()) return
        val counts = HashMap<String, Int>()
        d.beginTransaction()
        try {
            for (k in old) {
                val profile = k.substringAfter(':', "")
                when (k.substringBefore(':')) {
                    "watch_spots" -> json(Prefs.text(k))?.let { o ->
                        for (key in o.keys()) {
                            val s = o.optJSONObject(key) ?: continue
                            d.insertWithOnConflict("spots", null, ContentValues().apply {
                                put("profile", profile); put("key", key); put("p", s.optDouble("p").toFloat()); put("ms", s.optLong("ms")); put("d", s.optLong("d")); put("at", s.optLong("at"))
                            }, SQLiteDatabase.CONFLICT_REPLACE)
                            counts.merge("spots", 1, Int::plus)
                        }
                    }
                    "watched_eps", "trakt_watched" -> Prefs.set(k).forEach { id ->
                        d.insertWithOnConflict("marks", null, ContentValues().apply {
                            put("profile", profile); put("kind", if (k.startsWith("watched_eps")) "mine" else "trakt"); put("id", id)
                        }, SQLiteDatabase.CONFLICT_IGNORE)
                        counts.merge("marks", 1, Int::plus)
                    }
                    "trakt_queue" -> try { JSONArray(Prefs.text(k).ifEmpty { "[]" }) } catch (err: Exception) { LogFile.failed("Store.migrate", err); JSONArray() }.let { a -> // why: an unreadable value reads as the default
                        for (i in 0 until a.length()) {
                            val job = a.optJSONObject(i) ?: continue
                            d.insert("trakt_queue", null, ContentValues().apply { put("job", job.toString()) })
                            counts.merge("queue", 1, Int::plus)
                        }
                    }
                    "watch_next" -> json(Prefs.text(k))?.let { o ->
                        for (title in o.keys()) {
                            val c = o.optJSONObject(title) ?: continue
                            d.insertWithOnConflict("watch_next", null, ContentValues().apply { put("title", title); put("program", c.optLong("p")); put("video", c.optString("v")) }, SQLiteDatabase.CONFLICT_REPLACE)
                            counts.merge("cards", 1, Int::plus)
                        }
                    }
                    // Live TV's recent channels, newest first (the last one watched is the newest)
                    "live_recent", "live_last" -> {
                        val ids = (if (k == "live_last") listOf(Prefs.text(k)) else Prefs.text(k).split('\n')).filter { it.isNotEmpty() }
                        val now = System.currentTimeMillis() + (if (k == "live_last") 1 else 0)
                        ids.forEachIndexed { i, id ->
                            d.insertWithOnConflict("live_recent", null, ContentValues().apply { put("channel", id); put("at", now - i) }, SQLiteDatabase.CONFLICT_REPLACE)
                            counts.merge("live recent", 1, Int::plus)
                        }
                    }
                    "dead_sources" -> json(Prefs.text(k))?.let { o ->
                        for (key in o.keys()) {
                            d.insertWithOnConflict("dead_sources", null, ContentValues().apply { put("key", key); put("at", o.optLong(key)) }, SQLiteDatabase.CONFLICT_REPLACE)
                            counts.merge("dead", 1, Int::plus)
                        }
                    }
                }
            }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
        // only once every row is in: the old lists go
        Prefs.removeWhere { it in old }
        if (LogFile.debugLogging) Timber.tag(TAG).d("migrated ${old.sorted().joinToString(",")}: $counts")
    }

    private fun json(t: String) = try { JSONObject(t.ifEmpty { "{}" }) } catch (err: Exception) { LogFile.failed("Store.json", err); null } // why: an unreadable value reads as the default
}
