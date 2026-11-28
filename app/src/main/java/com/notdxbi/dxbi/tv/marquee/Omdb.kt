package com.notdxbi.dxbi.tv.marquee

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Rotten Tomatoes and Metacritic scores, from OMDb (by IMDb id): through your Marquee server when it has
 * an OMDb key (the key stays there), else with the key typed in Settings.
 * Each title is looked up once and kept on the TV for the days set in Settings, so rows reuse the
 * cache. A free key allows a limited number of lookups a day: Marquee stops at [DAILY_STOP].
 */
object Omdb {
    class Scores(val rt: String, val mc: String)

    sealed class Test {
        class Works(val rt: String?) : Test()
        class Rejected(val why: String) : Test()
        class Unreachable(val why: String) : Test()
    }

    private const val DAILY_STOP = 900
    private val memory = ConcurrentHashMap<String, Scores>()
    private val asking = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val limit = Semaphore(3)
    private var cache: android.content.SharedPreferences? = null

    fun init(context: Context) { cache = context.applicationContext.getSharedPreferences("omdb", Context.MODE_PRIVATE) }

    fun clear(context: Context) {
        memory.clear()
        context.getSharedPreferences("omdb", Context.MODE_PRIVATE).edit().clear().apply()
    }

    private val viaServer get() = MarqueeServer.has("omdb")
    val enabled get() = (viaServer || Prefs.omdbKey.isNotEmpty()) && (Prefs.showRt || Prefs.showMc)

    /** "🍅 92%" and "Metacritic 80", as switched on in Settings: empty until the title is looked up */
    fun labels(id: String): List<String> {
        val o = known(id) ?: return emptyList()
        return listOfNotNull(
            o.rt.takeIf { it.isNotEmpty() && Prefs.showRt }?.let { "🍅 $it" },
            o.mc.takeIf { it.isNotEmpty() && Prefs.showMc }?.let { "Metacritic $it" },
        )
    }

    private fun imdbOf(id: String) = id.substringBefore(':').takeIf { it.startsWith("tt") }

    /** The scores already known for a title (from memory or the TV's cache), else null */
    fun known(id: String): Scores? {
        val tt = imdbOf(id) ?: return null
        memory[tt]?.let { return it }
        val saved = cache?.getString(tt, null) ?: return null
        val parts = saved.split('|')
        if (parts.size < 3) return null
        val age = System.currentTimeMillis() - (parts[2].toLongOrNull() ?: 0)
        if (age > Prefs.cacheDays * 86_400_000L) return null
        return Scores(parts[0], parts[1]).also { memory[tt] = it }
    }

    /** Looks the title up when it isn't known yet, then calls [done] on the main thread */
    fun fetch(id: String, done: () -> Unit) {
        if (!enabled) return
        val tt = imdbOf(id) ?: return
        if (known(id) != null || !asking.add(tt)) return
        // the server keeps its own daily budget; the TV counts only lookups with its own key
        val server = viaServer
        if (!server && !countToday()) { asking.remove(tt); return }
        scope.launch {
            val s = limit.withPermit { withContext(Dispatchers.IO) {
                if (server) serverCall(tt) ?: Prefs.omdbKey.takeIf { it.isNotEmpty() && countToday() }?.let { k -> call(k, tt)?.takeIf { it.optString("Response") == "True" }?.let(::read) }
                else call(Prefs.omdbKey, tt)?.takeIf { it.optString("Response") == "True" }?.let(::read)
            } }
            asking.remove(tt)
            if (s == null) return@launch
            memory[tt] = s
            cache?.edit()?.putString(tt, "${s.rt}|${s.mc}|${System.currentTimeMillis()}")?.apply()
            done()
        }
    }

    /** One lookup with a new key (The Shawshank Redemption), before it's saved */
    suspend fun test(key: String): Test = withContext(Dispatchers.IO) {
        try {
            val r = Api.http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url("https://www.omdbapi.com/?i=tt0111161&apikey=${java.net.URLEncoder.encode(key, "UTF-8")}").build()).execute()
            r.use {
                val body = it.body?.string().orEmpty()
                val json = try { JSONObject(body) } catch (_: Exception) { null }
                when {
                    json?.optString("Response") == "True" -> Test.Works(read(json).rt.ifEmpty { null })
                    json != null -> Test.Rejected(json.optString("Error", "HTTP ${it.code}"))
                    else -> Test.Rejected("HTTP ${it.code}")
                }
            }
        } catch (e: Exception) { Test.Unreachable(e.message ?: "no answer") }
    }

    private fun call(key: String, tt: String): JSONObject? = try {
        Api.http.newCall(Request.Builder().url("https://www.omdbapi.com/?i=$tt&apikey=${java.net.URLEncoder.encode(key, "UTF-8")}").build()).execute().use {
            JSONObject(it.body?.string().orEmpty())
        }
    } catch (_: Exception) { null }

    /** The server's answer ({imdb, rt, mc}); null when it can't answer (no key there, budget spent, unreachable) */
    private fun serverCall(tt: String): Scores? = try {
        MarqueeServer.http.newCall(Request.Builder().url(MarqueeServer.normal(MarqueeServer.address) + "/omdb/$tt.json").build()).execute().use {
            if (!it.isSuccessful) null else JSONObject(it.body?.string().orEmpty()).let { j -> Scores(j.optString("rt"), j.optString("mc")) }
        }
    } catch (_: Exception) { null }

    private fun read(json: JSONObject): Scores {
        val ratings = json.optJSONArray("Ratings").objects()
        val rt = ratings.firstOrNull { it.optString("Source") == "Rotten Tomatoes" }?.optString("Value").orEmpty()
        val mc = json.optString("Metascore").takeIf { it.isNotEmpty() && it != "N/A" }.orEmpty()
        return Scores(rt, mc)
    }

    /** Counts a lookup against today's allowance; false once it's used up */
    @Synchronized private fun countToday(): Boolean {
        val c = cache ?: return true
        val day = System.currentTimeMillis() / 86_400_000L
        val n = if (c.getLong("_day", -1) == day) c.getInt("_count", 0) else 0
        if (n >= DAILY_STOP) return false
        c.edit().putLong("_day", day).putInt("_count", n + 1).apply()
        return true
    }
}
