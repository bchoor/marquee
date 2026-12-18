package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * Characters for Search's suggestions ("cartman": Eric Cartman, in South Park). Film and TV databases list a part
 * only under the people who play it, so a character's own name finds nothing there. Wikidata's open graph names
 * the work a character is in (P1441, "present in work") and that work's IMDb id (P345), which is all a title page
 * needs. Free and keyless; only characters tied to a film or show with an IMDb id are suggested.
 */
object Characters {
    private const val API = "https://www.wikidata.org/w/api.php?format=json"
    /** Wikimedia asks every app to name itself with a way to reach it; an app that doesn't gets 10 calls a minute */
    private val agent = "Marquee/${dev.icaruslab.marquee.BuildConfig.VERSION_NAME} (https://marquee.icaruslab.dev)"

    /** Up to [max] characters whose name the letters fit, each with the IMDb id of the film or show they are in */
    suspend fun suggest(text: String, max: Int): List<Tmdb.Suggestion> = offMain {
        try {
            val q = java.net.URLEncoder.encode(text.trim(), "UTF-8")
            val found = read("$API&action=wbsearchentities&type=item&language=en&limit=$SEARCHED&search=$q") { j ->
                j.optJSONArray("search").objects().map { it.optString("id") to it.optString("label") }
            }.filter { (id, label) -> id.isNotEmpty() && label.isNotBlank() }
            if (found.isEmpty()) return@offMain emptyList()
            // each one's work, when it has one: the first it is "present in"
            val workOf = entities(found.map { it.first }).mapNotNull { (id, e) -> snak(e, "P1441")?.optJSONObject("value")?.optString("id")?.takeIf { it.isNotEmpty() }?.let { id to it } }.toMap()
            if (workOf.isEmpty()) return@offMain emptyList()
            val imdbOf = entities(workOf.values.distinct()).mapNotNull { (id, e) ->
                snak(e, "P345")?.optString("value")?.takeIf { it.startsWith("tt") }?.let { id to it }
            }.toMap()
            found.mapNotNull { (id, label) -> workOf[id]?.let { imdbOf[it] }?.let { Tmdb.Suggestion(label, "Character", imdb = it) } }
                .distinctBy { it.text.lowercase() }.take(max)
        } catch (err: Exception) { LogFile.failed("Characters.suggest", err); emptyList() }
    }

    /** Wikidata's items by id, their claims only */
    private suspend fun entities(ids: List<String>): List<Pair<String, JSONObject>> =
        read("$API&action=wbgetentities&props=claims&ids=${ids.joinToString("%7C")}") { j ->
            j.optJSONObject("entities")?.let { all -> ids.mapNotNull { id -> all.optJSONObject(id)?.let { id to it } } }.orEmpty()
        }

    /** The first value of an item's claim [prop] (its "datavalue": an item id or a text in "value") */
    private fun snak(e: JSONObject, prop: String): JSONObject? = e.optJSONObject("claims")?.optJSONArray(prop).objects().firstOrNull()
        ?.optJSONObject("mainsnak")?.optJSONObject("datavalue")

    /** One answer, fetched and parsed off the main thread */
    private suspend fun <T> read(url: String, parse: (JSONObject) -> T): T = withContext(Dispatchers.IO) {
        Api.http.newCall(Request.Builder().url(url).header("User-Agent", agent).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiError("${r.code} from ${r.request.url.host}")
            parse(JSONObject(r.body!!.string()))
        }
    }

    /** Names Wikidata is asked about per search: characters share names with people and places, so a few more than shown */
    private const val SEARCHED = 7
}
