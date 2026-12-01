package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * What every TV of the household shares through a Marquee server (GET/PUT /household): the Trakt app's
 * client ID and secret, the main user's name and the profiles (names and Trakt pictures). Sign-ins, tokens
 * and spots stay on each TV. This TV always keeps its own copy, so it works the same with no server or
 * with the server down; the newer copy (updatedAt) wins.
 */
object Household {
    private val JSON = "application/json".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var applying = false

    private val at get() = Prefs.text("household_at").toLongOrNull() ?: 0L

    private fun doc(): JSONObject = JSONObject()
        .put("traktClientId", Prefs.text("trakt_client_id"))
        .put("traktClientSecret", Prefs.text("trakt_client_secret"))
        .put("mainName", Prefs.text("profile_main_name"))
        .put("profiles", JSONArray().apply {
            (listOf("") + Plugins.profiles).forEach { p -> put(JSONObject().put("name", p).put("avatar", Prefs.text("trakt_avatar:$p")).put("label", Prefs.text("profile_label:$p"))) }
        })
        .put("updatedAt", at)

    /** Something shared changed on this TV: stamp it and pass it on to the server */
    fun changed() {
        if (applying) return
        Prefs.setText("household_at", System.currentTimeMillis().toString())
        push()
    }

    /** The server this TV's copy was last matched with: a different server is read first and never written over */
    private fun matched() = Prefs.text("household_server") == MarqueeServer.normal(MarqueeServer.address)

    private fun push() {
        if (!MarqueeServer.connected || !matched()) return
        val body = doc().toString()
        scope.launch {
            try {
                MarqueeServer.http.newCall(Request.Builder().url(MarqueeServer.normal(MarqueeServer.address) + "/household").put(body.toRequestBody(JSON)).build()).execute().close()
            } catch (_: Exception) {}
        }
    }

    /** Reads the server's copy; true when it changed this TV's. A TV with the newer copy sends it instead */
    suspend fun pull(): Boolean = withContext(Dispatchers.IO) {
        if (!MarqueeServer.connected) return@withContext false
        val remote = try {
            MarqueeServer.http.newCall(Request.Builder().url(MarqueeServer.normal(MarqueeServer.address) + "/household")
                .cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                when {
                    r.code == 404 -> JSONObject()
                    r.isSuccessful -> JSONObject(r.body?.string().orEmpty())
                    else -> null
                }
            }
        } catch (_: Exception) { null } ?: return@withContext false
        val theirs = remote.optLong("updatedAt")
        val cur = MarqueeServer.normal(MarqueeServer.address)
        val was = Prefs.text("household_server")
        if (was != cur) Prefs.setText("household_server", cur)
        if (was.isNotEmpty() && was != cur) {
            // another server than this TV's copy came from: take its copy (whatever the times say), keep this TV's own when it has none
            if (theirs > 0) { apply(remote); return@withContext true }
            return@withContext false
        }
        // a TV with nothing of its own (new, or only stamped by a refresh) takes the server's copy, whatever the times say
        val empty = Plugins.profiles.isEmpty() && Plugins.mainName.isEmpty() && Prefs.text("trakt_client_id").isEmpty()
        if (empty && theirs > 0) { apply(remote); return@withContext true }
        if (theirs < at) { push(); return@withContext false }
        if (theirs == at) return@withContext false
        apply(remote)
        true
    }

    private fun apply(d: JSONObject) {
        applying = true
        try {
            Prefs.setText("trakt_client_id", d.optString("traktClientId"))
            Prefs.setText("trakt_client_secret", d.optString("traktClientSecret"))
            Prefs.setText("profile_main_name", d.optString("mainName"))
            val names = mutableSetOf<String>()
            d.optJSONArray("profiles")?.let { a ->
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val n = o.optString("name")
                    if (n.isNotEmpty()) names += n
                    if (n.isNotEmpty() && o.has("label")) Prefs.setText("profile_label:$n", o.optString("label"))
                    // a profile with no picture on the server keeps the one this TV has
                    o.optString("avatar").takeIf { it.startsWith("http") }?.let { Prefs.setText("trakt_avatar:$n", it) }
                }
            }
            Prefs.setSet("profiles", names)
            if (Plugins.profile.isNotEmpty() && Plugins.profile !in names) { Prefs.setText("profile", ""); Session.addons = emptyList() }
            Prefs.setText("household_at", d.optLong("updatedAt").toString())
        } finally { applying = false }
    }
}
