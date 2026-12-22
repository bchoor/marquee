package dev.icaruslab.marquee.marquee

import dev.icaruslab.marquee.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * What a Nuvio account carries to every TV signed in to it, beside profiles and add-ons:
 *  - the profile's Jellyfin sign-in, kept in the profile's media servers exactly as Nuvio's own app keeps them
 *    (sync_pull_media_servers / sync_push_media_servers, provider "jellyfin"), so Nuvio's app sees it too;
 *    a profile with none of its own uses the first profile's;
 *  - the Marquee server's address, kept under "marquee" in the first profile's TV settings (sync_*_profile_settings_blob,
 *    platform "tv"; Nuvio's app reads only that blob's "features", and Marquee sends the blob back whole).
 * Nothing is sent for a Stremio profile or without a Nuvio account.
 */
object NuvioSync {
    private const val JELLYFIN = "jellyfin"
    private const val MAIN = 1

    /** The Nuvio profile index of [key], or null for a Stremio profile / no Nuvio account */
    private fun index(key: String): Int? = if (!Nuvio.signedIn || Extensions.isStremio(key)) null
        else (Nuvio.profile(key) ?: Nuvio.profiles.firstOrNull()?.takeIf { key.isEmpty() })?.index

    private suspend fun servers(i: Int): JSONArray {
        val rows = JSONArray(Nuvio.rpc("sync_pull_media_servers", JSONObject().put("p_profile_id", i)))
        return rows.optJSONObject(0)?.optJSONArray("servers_json") ?: JSONArray()
    }

    /**
     * Brings this TV in line with the account for the profile in use: its Jellyfin sign-in, else the first profile's
     * (with neither, a sign-in that came from the account is signed out; one made on this TV stays), and the Marquee
     * server's address. True when something changed.
     */
    suspend fun pull(key: String = Extensions.profile): Boolean {
        val i = index(key) ?: return false
        var changed = false
        fun jellyfin(list: JSONArray) = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            .firstOrNull { it.optString("provider_id") == JELLYFIN && it.optBoolean("enabled", true) && it.optString("token").isNotEmpty() && !Emby.declined(it) }
        // a profile without its own Jellyfin uses the first profile's: one sign-in covers every profile on the account
        val jf = jellyfin(servers(i)) ?: if (i != MAIN) jellyfin(servers(MAIN)) else null
        when {
            jf != null && !Emby.same(jf) -> { Emby.useSynced(jf, key); changed = true }
            jf != null -> {}
            Emby.signedIn && Emby.fromNuvio.isNotEmpty() -> { Emby.signOut(); changed = true }
        }
        val address = try { blob()?.optJSONObject("marquee")?.optString("server_url").orEmpty() } catch (err: Exception) { LogFile.failed("NuvioSync.pull", err); "" } // why: an unreadable value reads as the default
        if (address.isNotEmpty() && address != MarqueeServer.address) { Prefs.setText("server_url", address); changed = true }
        if (LogFile.debugLogging) Timber.tag("MarqueeNuvioSync").d("pulled profile $i: jellyfin=${jf != null} server=${address.isNotEmpty()} changed=$changed")
        return changed
    }

    /** Sends this TV's Jellyfin sign-in to the profile in use, replacing that profile's Jellyfin entry for the same user */
    suspend fun pushJellyfin(key: String = Extensions.profile) {
        val i = index(key) ?: return
        val mine = Emby.synced() ?: return
        val list = servers(i)
        val out = JSONArray()
        var id: String? = null
        for (n in 0 until list.length()) {
            val s = list.optJSONObject(n) ?: continue
            val same = s.optString("provider_id") == JELLYFIN && s.optString("remote_server_id") == mine.optString("remote_server_id") &&
                s.optString("remote_user_id") == mine.optString("remote_user_id")
            if (same) { id = s.optString("id").ifEmpty { null }; continue }
            out.put(s)
        }
        id?.let { mine.put("id", it) }
        out.put(mine)
        Nuvio.rpc("sync_push_media_servers", JSONObject().put("p_profile_id", i).put("p_servers", out))
        Emby.useSynced(mine, key)
        if (LogFile.debugLogging) Timber.tag("MarqueeNuvioSync").d("pushed jellyfin to profile $i (${out.length()} servers)")
    }

    /** The first profile's TV settings blob, as the account has it (null when it has none) */
    private suspend fun blob(): JSONObject? {
        val rows = JSONArray(Nuvio.rpc("sync_pull_profile_settings_blob", JSONObject().put("p_profile_id", MAIN).put("p_platform", "tv")))
        return rows.optJSONObject(0)?.optJSONObject("settings_json")
    }

    /** Keeps the Marquee server's address on the account (the blob's other parts go back as they were) */
    suspend fun pushServer(address: String) {
        if (!Nuvio.signedIn) return
        val b = blob() ?: JSONObject()
        b.put("marquee", (b.optJSONObject("marquee") ?: JSONObject()).put("server_url", address))
        Nuvio.rpc("sync_push_profile_settings_blob", JSONObject().put("p_profile_id", MAIN).put("p_settings_json", b).put("p_platform", "tv"))
        if (LogFile.debugLogging) Timber.tag("MarqueeNuvioSync").d("pushed server address")
    }
}
