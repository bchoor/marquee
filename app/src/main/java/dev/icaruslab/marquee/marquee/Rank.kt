package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * A source, read from what its add-on says about it (name, title, file name).
 * Ranked to play (see playOrder): 4K > 1080p > 720p, then the add-on order of Settings → Add-ons
 *, then Dolby Vision > HDR10+ > HDR10 > HDR > SDR, then the
 * bitrate; sound (DTS last, still listed) and disc > web only break ties. Cached (instant) sources come first, since the others only start a download.
 */
class Source(val addon: Addon, val json: JSONObject) {
    /** Debug builds: reading a source is the section "mq.parse" (tools/screens/smooth.sh) */
    private val readStart = System.nanoTime()
    val url: String = json.optString("url")
    val name: String = json.optString("name")
    private val text: String = listOf(name, json.optString("title"), json.optString("description")).joinToString("\n")
    /** An add-on's seed count text ("👤 14"): how many share the file, null when the add-on doesn't say */
    val seeds: Int? = Regex("""👤\s*(\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull()
    val fileName: String = json.optJSONObject("behaviorHints")?.optString("filename")?.ifEmpty { null }
        ?: text.lines().map { it.trim() }.firstOrNull { Regex("""\.(mkv|mp4|avi|ts|m2ts)\b""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        ?: json.optString("title").lines().firstOrNull().orEmpty().ifEmpty { json.optString("description").lines().firstOrNull().orEmpty() }
    private val all = "$text\n$fileName"
    /** The languages the add-on's text states, as flags (Langs) */
    val langs: List<String> = Langs.inText(all)

    private fun has(re: String) = Regex(re, RegexOption.IGNORE_CASE).containsMatchIn(all)

    /**
     * How long the file runs, in minutes, when the add-on says so ("⏱ 2h 15m", "Duration: 1:52:30",
     * "136 min"); an add-on whose lines carry no running time has sources with 0. [duration] says it in words.
     */
    val minutes: Int = run {
        val t = text
        // some add-ons write "🕛 55m:12s" or "🕛 1h:52m:30s"
        Regex("""(?:🕛|⏱️?|⌚|🕒)\s*(?:(\d{1,2})\s?h\s?:?\s?)?(\d{1,2})\s?m\b""").find(t)?.let { m ->
            return@run ((m.groupValues[1].toIntOrNull() ?: 0) * 60 + m.groupValues[2].toInt())
        }
        Regex("""(?:🕛|⏱️?|⌚|🕒|duration[:\s]*)\s*(\d{1,2}):(\d{2}):\d{2}""", RegexOption.IGNORE_CASE).find(t)?.let { m ->
            return@run (m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt())
        }
        Regex("""\b(\d{1,2})\s?h(?:rs?|ours?)?\s?(\d{1,2})\s?m(?:in|ins)?\b""", RegexOption.IGNORE_CASE).find(t)?.let { m ->
            return@run (m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt())
        }
        Regex("""(?:🕛|⏱️?|⌚|🕒|duration[:\s]*)\s*(\d{1,3})\s?m(?:in|ins)?\b""", RegexOption.IGNORE_CASE).find(t)?.let { m ->
            return@run (m.groupValues[1].toInt())
        }
        Regex("""\b(\d{2,3})\s?min(?:s|utes)?\b""", RegexOption.IGNORE_CASE).find(t)?.let { m -> return@run (m.groupValues[1].toInt()) }
        0
    }.takeIf { it in 1..600 } ?: 0
    val duration: String = fmt(minutes)

    private fun fmt(min: Int) = when {
        min <= 0 || min > 600 -> ""
        min < 60 -> "$min min"
        else -> "${min / 60}h ${"%02d".format(min % 60)}m"
    }

    /** A file on the maintainer's own media server: always ready to play */
    val local: Boolean = addon.id == Emby.ADDON_ID

    /** A Marquee server extension's stream (a streaming service): always ready to play */
    val extension: Boolean = Extensions.owns(addon)

    val instant: Boolean = local || extension || run {
        val first = name.lines().firstOrNull().orEmpty()
        val bracket = Regex("""^\s*\[([^\]]+)]""").find(first)?.groupValues?.get(1)
        (bracket != null && Regex("""\+|⚡|instant|cached""", RegexOption.IGNORE_CASE).containsMatchIn(bracket)) ||
            Regex("""⚡|\binstant\b|\bcached\b""", RegexOption.IGNORE_CASE).containsMatchIn(first)
    }
    /** A link the add-on marks as not ready ("download", "uncached", ⏳ in its name line): playing it starts a download instead */
    val pending: Boolean = !instant && Regex("""\bdownload\b|\buncached\b|⏳""", RegexOption.IGNORE_CASE).containsMatchIn(name.lines().firstOrNull().orEmpty())

    val res: Int = when {
        has("""\b(?:2160p|4k|uhd)\b""") -> 2160
        has("""\b1440p\b""") -> 1440
        has("""\b(?:1080p|fhd)\b""") -> 1080
        has("""\b720p\b""") -> 720
        has("""\b(?:576p|480p|360p|sd|dvdrip|xvid)\b""") -> 480
        else -> 0
    }

    val kind: String = when {
        has("""\bremux\b""") -> "Remux"
        has("""\b(?:blu-?ray|bdrip|brrip|bdremux|bd25|bd50)\b""") -> "BluRay"
        has("""\bweb[ .-]?(?:dl|rip)?\b""") -> "WEB"
        has("""\bhdtv\b""") -> "HDTV"
        has("""\b(?:cam|hdcam|camrip|telesync|hdts|ts|tc)\b""") -> "CAM"
        else -> ""
    }

    /** A WEB release ripped from the stream (WEBRip) rather than downloaded as is (WEB-DL) */
    val webRip: Boolean = kind == "WEB" && has("""\bweb[ .-]?rip\b""")

    /** Screener copies (DVDScr, BDScr, Screener): hidden with CAM and TS in Settings */
    val screener: Boolean = has("""\b(?:dvd-?scr|bd-?scr|screener|scr)\b""")

    val dv: Boolean = has("""\b(?:dv|dovi|dolby[ .-]?vision)\b""")
    /** Blu-ray Dolby Vision is profile 7 (two layers): this TV plays its HDR10 picture instead */
    val dv7: Boolean = dv && (kind == "Remux" || kind == "BluRay") && !has("""\b(?:p8|dv ?8|profile ?8)\b""")
    val hdr: Boolean = dv || has("""\bhdr(?:10\+?)?\b""")
    val imax: Boolean = has("""\bimax\b""")
    /** Which cut of the film it is, when the name says (a plain release says nothing) */
    val edition: String = when {
        has("""\bextended\b""") -> "EXTENDED"
        has("""\bdirector'?s?[ .-]?cut\b|\bdc\b""") -> "DIRECTOR'S CUT"
        has("""\bfinal[ .-]?cut\b""") -> "FINAL CUT"
        has("""\bunrated\b""") -> "UNRATED"
        has("""\buncut\b""") -> "UNCUT"
        has("""\bspecial[ .-]?edition\b""") -> "SPECIAL EDITION"
        has("""\bcriterion\b""") -> "CRITERION"
        has("""\btheatrical\b""") -> "THEATRICAL"
        else -> ""
    }
    val remastered: Boolean = has("""\bremaster(?:ed)?\b""")
    val lesser: Boolean = has("""\b(?:ai[ ._-]?upscal\w*|upscal\w*|\d{2,3}fps|hfr|3d|h?sbs)\b""")

    val audio: String = run {
        val atmos = has("""\batmos\b""")
        var a = when {
            has("""\btrue[ .-]?hd""") -> "TrueHD"
            has("""\b(?:ddp|dd\+|e-?ac-?3|dolby[ .-]?digital[ .-]?plus)""") -> "DD+"
            has("""\bdts[ .-]?(?:hd|ma|x)""") -> "DTS-HD"
            has("""\bdts\b""") -> "DTS"
            has("""\b(?:dd|ac-?3|dolby[ .-]?digital)[ .]?(?:[257]\.[01])?\b""") -> "DD"
            has("""\bflac\b""") -> "FLAC"
            has("""\b(?:aac|opus)\b""") -> "AAC"
            atmos -> "DD+"
            else -> ""
        }
        if (atmos && a.isNotEmpty()) a += " Atmos"
        a
    }

    /** Sound the soundbar can't take (on ARC: Dolby Digital and DD+ only) is converted on the TV */
    val converted: Boolean = audio.startsWith("TrueHD") || audio.startsWith("DTS")

    val sizeBytes: Double = Regex("""(\d+(?:[.,]\d+)?)\s*(TiB|GiB|MiB|TB|GB|MB)\b""", RegexOption.IGNORE_CASE).find(all)?.let { m ->
        val n = m.groupValues[1].replace(",", ".").toDoubleOrNull() ?: 0.0
        n * when (m.groupValues[2].uppercase()) { "TIB" -> 1099511627776.0; "GIB" -> 1073741824.0; "MIB" -> 1048576.0; "TB" -> 1e12; "GB" -> 1e9; else -> 1e6 }
    } ?: 0.0

    val size: String = if (sizeBytes <= 0) "" else if (sizeBytes >= 1e9) "%.1f GB".format(sizeBytes / 1e9) else "%.0f MB".format(sizeBytes / 1e6)

    /** Dolby Vision 4, HDR10+ 3, HDR10 2 (Blu-ray DV plays its HDR10 picture here), other HDR 1, SDR 0 */
    val picture: Int = when {
        dv && !dv7 -> 4
        // Blu-ray Dolby Vision plays as HDR10 here, so it ranks (and is labelled) as HDR10 even when it says HDR10+
        dv7 -> 2
        has("""\bhdr10\+|\bhdr10plus\b""") -> 3
        has("""\bhdr10\b""") -> 2
        hdr -> 1
        else -> 0
    }

    /** Settings → Add-ons: this add-on's place in the order (0 first), for the play order */
    val addonRank: Int get() = Prefs.addonRank(addon.id)

    /** The release group at the end of the file name: Movie.2160p.WEB-DL.DV-NASHO.mkv → NASHO */
    val group: String = Regex("""-([A-Za-z0-9]{2,15})(?:\[[^\]]*])?(?:\.(?:mkv|mp4|avi|ts|m2ts))?\s*$""", RegexOption.IGNORE_CASE)
        .find(fileName.trim())?.groupValues?.get(1)
        ?.takeIf { it.uppercase() !in setOf("DL", "HD", "RIP", "WEB", "X264", "X265", "H264", "H265", "HEVC", "AVC", "DTS", "MA", "DDP", "AAC", "AC3", "ATMOS", "HDR", "DV", "SDR", "UHD", "4K", "2160P", "1080P", "720P") }
        .orEmpty()

    val sound: Int = when (audio) {
        "DD+ Atmos" -> 9; "DD+" -> 8; "TrueHD Atmos" -> 7; "DD" -> 6; "TrueHD" -> 5; "FLAC" -> 4; "AAC" -> 3; "" -> 2
        else -> 1 // DTS of any kind: last, but listed
    }

    val kindScore: Int = when (kind) { "Remux" -> 4; "BluRay" -> 3; "WEB" -> 2; "HDTV" -> 1; "CAM" -> -50; else -> 0 }
    val resTier: Int = when { res >= 2160 -> 4; res >= 1440 -> 3; res >= 1080 -> 2; res >= 720 -> 1; else -> 0 }

    val score: Double = (if (instant) 1e9 else 0.0) + (if (pending) -1e9 else 0.0) +
        resTier * 1e7 + picture * 1e6 +
        // Settings → Stream list → Rank sources by "Add-on order, then resolution": each place in the order outweighs the whole resolution span
        (if (Prefs.addonFirst) -addonRank.coerceAtMost(9) * 5e7 else 0.0) +
        (sizeBytes / 1e9).coerceIn(0.0, 999.0) * 100 + sound * 5 + kindScore -
        (if (lesser) 5e8 else 0.0)

    /** The picture, for the card's left tile under the resolution */
    val pictureLabel: String = when {
        dv7 -> "HDR10"
        dv -> "DV"
        has("""\bhdr10\+|\bhdr10plus\b""") -> "HDR10+"
        hdr -> "HDR"
        else -> "SDR"
    }

    /** The flags on the card's top line, in reading order (resolution, picture and sound are on the tile) */
    fun badges(): List<Pair<String, Badge>> = buildList {
        if (local) add("IN YOUR LIBRARY" to Badge.LIB)
        // a download already under way says how far it has got (Downloads.kt)
        if (pending) {
            val st = Downloads.status(this@Source)
            when {
                st?.stuck == true -> add(st.badge to Badge.DOWN)
                st != null -> add(st.badge to Badge.WARN)
                else -> add("DOWNLOAD FIRST" to Badge.WARN)
            }
            // how many share it (the add-on's 👤 N): 0 never downloads, so it shows red
            seeds?.let { add("👤 $it" to if (it == 0) Badge.DOWN else Badge.TAG) }
        }
        if (edition.isNotEmpty()) add(edition to when (edition) {
            "EXTENDED" -> Badge.EXTENDED
            "THEATRICAL" -> Badge.THEATRICAL
            "DIRECTOR'S CUT", "FINAL CUT" -> Badge.CUT
            else -> Badge.TAG
        })
        if (remastered) add("REMASTERED" to Badge.TAG)
        if (imax) add("IMAX" to Badge.IMAX)
        if (kind == "Remux") add("REMUX" to Badge.STRONG) else if (kind == "BluRay") add("BLU-RAY" to Badge.TAG) else if (kind == "WEB") add("WEB" to Badge.TAG)
    }

    /** The sound, for the tile under the picture: "TrueHD · Atmos" */
    val soundLabel: String = audio.replace(" Atmos", " · Atmos")
    val atmos: Boolean = audio.endsWith("Atmos")
    /** Five channels or more: Atmos, TrueHD, DTS-HD, or 5.1 / 7.1 in its name */
    val surround: Boolean = atmos || audio.startsWith("TrueHD") || audio.startsWith("DTS-HD") || has("""\b[5-7][ .]1\b""")

    val resLabel: String = when { res >= 2160 -> "4K"; res > 0 -> "${res}p"; else -> "?" }

    /**
     * True when the file is plainly another film whose name ends in this one's title: some add-ons search by
     * words, so "The Last Dance" also brings "Venom.The.Last.Dance". The title must start the file name
     * (after any [tags] or "www.site.org -"); a file that doesn't carry the title at all is kept (alt titles).
     */
    fun otherFilm(title: String): Boolean {
        fun norm(s: String) = " " + s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim() + " "
        val t = norm(title)
        if (t.isBlank()) return false
        val f = norm(fileName.replace(LEADING_TAGS, ""))
        val at = f.indexOf(t)
        return at > 0
    }

    /**
     * True when this looks like another country's or language's version of the show on the page, or another show
     * whose name ends in this one's title. It stays listed, after the rest, never played by itself over one that
     * matches, and never a reason to hide another. Set by [place]; false while nothing is known.
     */
    var aside = false // why: a mark on one source, set once from the show's details, not a step of a flow
        private set

    /**
     * [language] is the show's original language (ISO code, "" unknown), [countries] where it was made (ISO codes,
     * empty unknown), [mine] the viewer's languages. With the original language unknown, languages are not judged.
     */
    fun place(title: String, language: String, countries: Set<String>, mine: List<String>, episode: Boolean) {
        val name = fileName.replace(LEADING_TAGS, "")
        val words = title.split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return
        val titled = Regex(words.joinToString("""[\W_]+""") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
        // the title's own words are not a label ("The French Dispatch")
        val said = "$text\n$fileName".replace(titled, " ")
        // (a show in a language with no flag here is not judged: its own releases must not read as foreign)
        val tongue = Langs.ofTracks(listOf(language)).isNotEmpty() && !Langs.several(said) && Langs.otherThan(Langs.inText(said), mine + language)
        // a country right after the title, before the year or episode: "Title.US.S01E01"
        val tag = Regex("^(?i:${titled.pattern})" + """[ ._-]+\(?(US|USA|UK|AU|NZ|CA|NL|DE|FR|IN|IE)\)?(?=[ ._-]+(?:[Ss]\d|\(?(?:19|20)\d\d)|\.(?:mkv|mp4|avi|ts|m2ts)$|$)""")
            .find(name)?.groupValues?.get(1)?.let { countryCode(it) }
        val place = tag != null && countries.isNotEmpty() && tag !in countries
        aside = tongue || place || (episode && otherFilm(title))
    }

    /** True when the file name carries this very episode's number */
    fun names(season: Int, episode: Int): Boolean = season > 0 && SXXEXX.findAll(fileName).any { it.groupValues[1].toInt() == season && it.groupValues[2].toInt() == episode }

    /**
     * True when the file name plainly names another episode: an SxxExx that isn't this one, or a date ("Jeopardy 2026.11.30")
     * that isn't [airDay] ("2026-12-01"). This episode's own number settles it, whatever date the name carries. A name with neither is kept (season packs, odd names); an empty [airDay] skips the date check.
     */
    fun otherEpisode(season: Int, episode: Int, airDay: String): Boolean {
        if (names(season, episode)) return false
        Regex("""\b((?:19|20)\d{2})[. _-](0[1-9]|1[0-2])[. _-](0[1-9]|[12]\d|3[01])\b""").find(fileName)?.let { m ->
            if (airDay.isNotEmpty()) return m.groupValues.drop(1).joinToString("-") != airDay
        }
        val se = SXXEXX.find(fileName) ?: return false
        return season > 0 && (se.groupValues[1].toInt() != season || se.groupValues[2].toInt() != episode)
    }

    /** Which add-on it came from, and the line its name starts with where that adds something */
    val from: String = run {
        val first = name.lines().firstOrNull().orEmpty().replace(Regex("\\s+"), " ").trim()
        if (first.isEmpty() || first.equals(addon.name, true)) addon.name else "${addon.name} · ${first.take(28)}"
    }

    /**
     * Who the card says it is from: the add-on's own display name,
     * or your own server's name for a file in your library.
     */
    val provider: String = if (local) Emby.serverName else TitleActivity.short(addon.name)

    /** One colour per add-on, by its place in the add-on order, so they can be told apart at a glance */
    val providerColor: Int get() = Ui.addonColorAt(addon.id, local)

    /** What the player keeps this source's audio choice, DOWN and WILL PLAY under: one per file and provider */
    val key: String = (json.optString("infoHash").takeIf { it.isNotEmpty() }?.let { "$it/${json.optInt("fileIdx", 0)}" }
        ?: fileName.ifEmpty { url.substringBefore('?') }) + "@" + provider

    /**
     * The same file, whichever add-on found it: read from the stream's own
     * fields only. Its file name and size when it has a name, else its info hash and file index (whole GB, since add-ons
     * round differently). A file in your library stays its own card. The list keeps the best-scored copy.
     */
    val same: String = when {
        local -> key
        fileName.isNotEmpty() -> "${fileName.trim().lowercase()}|${Math.round(sizeBytes / 1e9)}"
        json.optString("infoHash").isNotEmpty() -> "${json.optString("infoHash").lowercase()}/${json.optInt("fileIdx", 0)}"
        else -> key
    }


    val headers: JSONObject? = json.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders")?.optJSONObject("request")

    init { if (dev.icaruslab.marquee.BuildConfig.DEBUG) MainWatch.note("mq.parse", System.nanoTime() - readStart) }

    companion object {
        /**
         * The source a saved or playing pick means. Same-named files of different sizes share a [key], so the size tells
         * them apart; with no size kept (an older pick) or none matching, the first with the key.
         */
        fun copyOf(list: List<Source>, key: String, bytes: Long): Source? =
            list.filter { it.key == key }.let { twins -> twins.firstOrNull { it.sizeBytes.toLong() == bytes } ?: twins.firstOrNull() }

        private val LEADING_TAGS = Regex("""^\s*(\[[^\]]*\]\s*|www\.\S+\s*-?\s*)+""", RegexOption.IGNORE_CASE)
        private val SXXEXX = Regex("""\bS(\d{1,4})[ ._-]?E(\d{1,4})\b""", RegexOption.IGNORE_CASE)

        /** Country names and short forms ("United Kingdom", "UK", "USA") as ISO codes */
        private val countryNames: Map<String, String> by lazy {
            java.util.Locale.getISOCountries().associateBy { java.util.Locale("", it).getDisplayCountry(java.util.Locale.ENGLISH).lowercase() } +
                java.util.Locale.getISOCountries().associateBy { it.lowercase() } + mapOf("uk" to "GB", "usa" to "US")
        }

        fun countryCode(name: String): String? = countryNames[name.trim().lowercase()]

        /** Marks the sources that are another version of [item] ([aside]), from its details and TMDB's original language */
        suspend fun placed(list: List<Source>, item: Item, videoId: String): List<Source> {
            if (list.isEmpty()) return list
            val imdb = if (item.id.startsWith("tt")) item.id.substringBefore(':') else item.id
            val meta = withTimeoutOrNull(5_000) { Session.meta(item.type, imdb) }
            val language = withTimeoutOrNull(5_000) { Tmdb.language(imdb, item.type) }.orEmpty()
                .let { if (it.isEmpty()) "" else Tmdb.languageCode(it).lowercase() }
            val countries = meta?.optString("country").orEmpty().split(',', '/').mapNotNull { countryCode(it) }.toSet()
            val mine = listOfNotNull(Prefs.audioLanguage, Prefs.homeLanguage)
            val title = item.name.ifEmpty { meta?.optString("name").orEmpty() }
            list.forEach { it.place(title, language, countries, mine, videoId.count { c -> c == ':' } >= 2) }
            return list
        }

        /** Settings → Sources limits, applied on the TV after the add-ons answer (best first) */
        /** [keep]: the source used last, never hidden by Settings > Sources, so the card Play starts (WILL PLAY) is on screen */
        fun limited(list: List<Source>, runtimeMin: Int = -1, keep: String = ""): List<Source> {
            // only a 1080p that would really stand in for it hides a 720p: this version, ready to play
            val has1080 = list.any { it.res in 1080..2159 && !it.aside && !it.pending && !DeadSources.isDead(it.key) }
            val kept = list.filter { s ->
                (keep.isNotEmpty() && s.key == keep) || !(Prefs.hideCam && (s.kind == "CAM" || s.screener)) &&
                    !(Prefs.hide720 && has1080 && s.res in 720..1079)
            }
            // files over the size limits are never hidden: they go after the rest (so behind More)
            fun big(s: Source) = (Prefs.max4kGb > 0 && s.res >= 2160 && s.sizeBytes > Prefs.max4kGb * 1e9) ||
                (Prefs.max1080Gb > 0 && s.res in 1080..2159 && s.sizeBytes > Prefs.max1080Gb * 1e9)
            val ranked = if (runtimeMin >= 0) kept.sortedWith(playOrder(runtimeMin))
                else if (Prefs.instantFirst) kept.sortedByDescending { it.score } else kept.sortedByDescending { it.score - if (it.instant) 1e9 else 0.0 }
            // sources that turned out dead go after everything else, still listed and pickable by hand (the sort is stable);
            // [keep] is the source picked last, which Play starts first whatever its place, so it is not pushed back
            return preferMine(ranked.sortedBy { big(it) }.sortedBy { DeadSources.isDead(it.key) && it.key != keep }.sortedBy { it.aside })
        }

        /** Mbps from the size over the running time (the add-on's, else the title's); 0 when either is unknown */
        fun mbps(s: Source, runtimeMin: Int): Double {
            val mins = s.minutes.takeIf { it > 0 } ?: runtimeMin
            return if (mins > 0 && s.sizeBytes > 0) s.sizeBytes * 8 / (mins * 60.0) / 1e6 else 0.0
        }

        /**
         * The order to play in: cached first, then resolution; within a resolution anything over 100 Mbps goes last;
         * then the add-on order of Settings → Add-ons, then DV/HDR, and the bitrate: up to 70 Mbps the higher the better, 70-100 the nearer 70
         * the better, unknown bitrate after those (bigger first).
         */
        private fun playOrder(runtimeMin: Int): Comparator<Source> {
            fun head(s: Source) = (if (s.instant && Prefs.instantFirst) 1e9 else 0.0) +
                (if (s.pending) -1e9 else 0.0) + (if (s.lesser) -5e8 else 0.0)
            fun band(r: Double) = when { r <= 0 -> 2; r <= 70 -> 0; r <= 100 -> 1; else -> 3 }
            val first = compareByDescending<Source> { head(it) }
            val byRes = if (Prefs.addonFirst) first.thenBy { it.addonRank }.thenByDescending { it.resTier }.thenBy { mbps(it, runtimeMin) > 100 }
                else first.thenByDescending { it.resTier }.thenBy { mbps(it, runtimeMin) > 100 }.thenBy { it.addonRank }
            return byRes
                .thenByDescending { it.picture }
                .thenBy { band(mbps(it, runtimeMin)) }
                .thenByDescending { mbps(it, runtimeMin).let { r -> when (band(r)) { 0 -> r; 1 -> -r; 2 -> it.sizeBytes; else -> -r } } }
                .thenByDescending { it.sound * 5 + it.kindScore }
        }

        /**
         * Settings → Local library → Prefer my copy. "When as good": an Emby file goes first when its
         * resolution and picture are at least those of the best add-on source. "Always": Emby files go first.
         */
        private fun preferMine(list: List<Source>): List<Source> {
            val mine = list.filter { it.local }
            if (mine.isEmpty() || Prefs.embyPrefer == 0) return list
            val best = list.firstOrNull { !it.local } ?: return list
            val first = if (Prefs.embyPrefer == 2) mine else mine.filter { it.resTier >= best.resTier && it.picture >= best.picture }
            return first + (list - first.toSet())
        }
    }
}

enum class Badge { TAG, STRONG, ON_ART, LIB, IMAX, SOLID, WARN, GOLD, GO, EXTENDED, THEATRICAL, CUT, IMDB, MC, DOWN }
