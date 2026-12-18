package dev.icaruslab.marquee.marquee

import org.json.JSONObject

/**
 * The profile's taste, read from what it watched on Trakt: how much of it is in each language and each genre.
 * Search and Discover order titles by it ([score]); with no Trakt sign-in there is no taste and every score is 0,
 * so lists keep their own order. Built in the background ([refresh]) and kept per profile, so ranking never waits
 * on Trakt.
 */
object Taste {
    /** A profile's taste: each language's and each genre's share of what it watched (0 to 1) */
    class Profile(val langs: Map<String, Double>, val genres: Map<String, Double>) {
        fun json(): JSONObject = JSONObject().put("langs", JSONObject(langs)).put("genres", JSONObject(genres))
    }

    private fun read(j: JSONObject?): Profile? {
        if (j == null) return null
        fun map(o: JSONObject?) = o?.keys()?.asSequence()?.associateWith { o.optDouble(it) }.orEmpty()
        return Profile(map(j.optJSONObject("langs")), map(j.optJSONObject("genres"))).takeIf { it.langs.isNotEmpty() }
    }

    private val kept = HashMap<String, Profile?>()

    /** The current profile's taste, or null (not signed in to Trakt, or not read yet) */
    val now: Profile? get() {
        if (!Trakt.signedIn) return null
        val p = Extensions.profile
        return synchronized(kept) {
            kept.getOrPut(p) { Prefs.text(KEY + p).takeIf { it.isNotEmpty() }?.let { t -> try { read(JSONObject(t)) } catch (err: Exception) { LogFile.failed("Taste.now", err); null } } } // why: an unreadable taste reads as none
        }
    }

    /** "Science Fiction", "science-fiction" and "Sci-Fi" style names as one key */
    fun key(genre: String) = genre.lowercase().filter { it.isLetter() }.let { if (it == "scifi") "sciencefiction" else it }

    /**
     * How well a title fits the taste: its language's share counts twice, plus its genres' average share.
     * 0 with no taste, or when the title carries neither language nor genres.
     */
    fun score(item: Item, t: Profile? = now): Double {
        if (t == null) return 0.0
        val g = item.genres.map { t.genres[key(it)] ?: 0.0 }
        return 2 * (t.langs[item.lang] ?: 0.0) + (if (g.isEmpty()) 0.0 else g.average())
    }

    /** The languages that are at least [LANG_MIN] of what the profile watched, the biggest share first */
    fun languages(t: Profile? = now): List<Pair<String, Double>> =
        t?.langs.orEmpty().filter { it.value >= LANG_MIN }.toList().sortedByDescending { it.second }

    /** Reads the profile's watched titles from Trakt and keeps their taste; at most once per [AGE_MS] unless [force] */
    suspend fun refresh(force: Boolean = false) {
        val p = Extensions.profile
        if (!Trakt.signedIn) return
        if (!force && System.currentTimeMillis() - (Prefs.text(AT + p).toLongOrNull() ?: 0L) < AGE_MS && now != null) return
        val watched = Trakt.watched() ?: return
        if (watched.isEmpty()) return
        val n = watched.size.toDouble()
        val langs = watched.filter { it.lang.isNotEmpty() }.groupingBy { it.lang }.eachCount().mapValues { it.value / n }
        val genres = watched.flatMap { it.genres.map(::key).distinct() }.groupingBy { it }.eachCount().mapValues { it.value / n }
        set(p, Profile(langs, genres))
        Prefs.setTextQuiet(AT + p, System.currentTimeMillis().toString())
    }

    /** Keeps [t] as [profile]'s taste (also the debug builds' "testTaste" hook) */
    fun set(profile: String, t: Profile?) {
        synchronized(kept) { kept[profile] = t }
        // kept on this TV only (not synced): each TV reads it from Trakt itself
        Prefs.setTextQuiet(KEY + profile, t?.json()?.toString().orEmpty())
    }

    /** Reads a taste from its JSON form ({"langs":{"hi":0.5},"genres":{"comedy":0.6}}) */
    fun parse(json: String): Profile? = try { read(JSONObject(json)) } catch (err: Exception) { LogFile.failed("Taste.parse", err); null } // why: an unreadable taste reads as none

    private const val KEY = "taste:"
    private const val AT = "taste_at:"
    private const val AGE_MS = 12 * 3600_000L
    /** A language below this share of what was watched gets no slots of its own in Discover */
    private const val LANG_MIN = 0.15
}
