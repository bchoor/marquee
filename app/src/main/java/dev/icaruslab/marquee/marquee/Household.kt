package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * What every TV of the household shares through a Marquee server (GET/PUT /household): the Trakt app's
 * client ID and secret. Profiles come from the signed-in accounts, never from here. Sign-ins, tokens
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
        .put("updatedAt", at)

    /** Something shared changed on this TV: stamp it and pass it on to the server */
    fun changed() {
        if (applying) return
        Prefs.setText("household_at", System.currentTimeMillis().toString())
        push()
    }

    /** The server this TV's copy was last matched with: a different server is read first and never written over */
    private fun matched() = Prefs.text("household_server") == MarqueeServer.normal(MarqueeServer.address)

    /** Sends this TV's copy, unless the server's is newer: then that one is taken (another TV's later edit wins) */
    private fun push() {
        if (!MarqueeServer.connected || !matched()) return
        scope.launch {
            try {
                val remote = read()
                if (remote != null && remote.optLong("updatedAt") > at) { apply(remote); return@launch }
                val body = doc().toString()
                MarqueeServer.http.newCall(Request.Builder().url(MarqueeServer.normal(MarqueeServer.address) + "/household").put(body.toRequestBody(JSON)).build()).execute().close()
            } catch (err: Exception) { LogFile.failed("household save", err) }
        }
    }

    /** The server's copy: empty when it has none yet, null when it can't be read */
    private fun read(): JSONObject? = MarqueeServer.http.newCall(Request.Builder().url(MarqueeServer.normal(MarqueeServer.address) + "/household")
        .cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
        when {
            r.code == 404 -> JSONObject()
            r.isSuccessful -> JSONObject(r.body?.string().orEmpty())
            else -> null
        }
    }

    /** Reads the server's copy and takes it; true when that changed this TV's own */
    suspend fun pull(): Boolean = withContext(Dispatchers.IO) {
        if (!MarqueeServer.connected) return@withContext false
        val remote = try { read() } catch (err: Exception) { LogFile.failed("Household.pull", err); null } ?: return@withContext false // why: not reachable: this TV keeps its own copy
        // the server is the source of truth: this TV takes its copy on every pull, and writes only after a user edit
        val cur = MarqueeServer.normal(MarqueeServer.address)
        Prefs.setText("household_server", cur)
        if (remote.optLong("updatedAt") == 0L) {
            // no household on the server yet: this TV may send its own once
            if (Prefs.text("trakt_client_id").isNotEmpty()) {
                if (at == 0L) Prefs.setText("household_at", System.currentTimeMillis().toString())
                push()
            }
            return@withContext false
        }
        val before = doc().apply { remove("updatedAt") }.toString()
        apply(remote)
        before != doc().apply { remove("updatedAt") }.toString()
    }

    private fun apply(d: JSONObject) {
        applying = true
        try {
            Prefs.setText("trakt_client_id", d.optString("traktClientId"))
            Prefs.setText("trakt_client_secret", d.optString("traktClientSecret"))
            Prefs.setText("household_at", d.optLong("updatedAt").toString())
        } finally { applying = false }
    }
}
