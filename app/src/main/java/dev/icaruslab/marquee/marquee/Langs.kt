package dev.icaruslab.marquee.marquee

/**
 * A source's spoken languages as flags. Only what
 * the add-on's text or the file itself says: flags it already sends ("🇬🇧 / 🇮🇹"), "Multi Audio", a release
 * name's language word (".FRENCH."), and an MKV's audio-track languages (FileRuns). Nothing is guessed.
 */
object Langs {
    /** Shown for "Multi Audio" / MULTi when no flags say which */
    const val MULTI = "Multi"

    /** A release name's language words, and the country each one's flag shows */
    private val words = mapOf(
        "ENGLISH" to "GB", "FRENCH" to "FR", "TRUEFRENCH" to "FR", "VFF" to "FR", "GERMAN" to "DE", "ITALIAN" to "IT",
        "SPANISH" to "ES", "CASTELLANO" to "ES", "LATINO" to "MX", "PORTUGUESE" to "PT", "DUTCH" to "NL", "POLISH" to "PL",
        "RUSSIAN" to "RU", "HINDI" to "IN", "TAMIL" to "IN", "TELUGU" to "IN", "JAPANESE" to "JP", "KOREAN" to "KR",
        "CHINESE" to "CN", "MANDARIN" to "CN", "TURKISH" to "TR", "ARABIC" to "SA", "SWEDISH" to "SE", "NORWEGIAN" to "NO",
        "DANISH" to "DK", "FINNISH" to "FI", "CZECH" to "CZ", "HUNGARIAN" to "HU", "GREEK" to "GR", "UKRAINIAN" to "UA",
    )
    private val wordRe = Regex("""(?<![A-Za-z])(${words.keys.joinToString("|")})(?![A-Za-z])""")
    private val multiRe = Regex("""\bmulti(?:[ ._-]?audio)?\b""", RegexOption.IGNORE_CASE)
    /** Two regional-indicator letters (a flag emoji); 🇺🇳-style pairs included as sent */
    private val flagRe = Regex("""[\x{1F1E6}-\x{1F1FF}]{2}""")

    /** ISO 639 (2 or 3 letters, as an MKV Language/LanguageIETF states it) to a flag's country */
    private val iso = mapOf(
        "en" to "GB", "eng" to "GB", "fr" to "FR", "fre" to "FR", "fra" to "FR", "de" to "DE", "ger" to "DE", "deu" to "DE",
        "it" to "IT", "ita" to "IT", "es" to "ES", "spa" to "ES", "pt" to "PT", "por" to "PT", "nl" to "NL", "dut" to "NL",
        "nld" to "NL", "pl" to "PL", "pol" to "PL", "ru" to "RU", "rus" to "RU", "hi" to "IN", "hin" to "IN", "ta" to "IN",
        "tam" to "IN", "te" to "IN", "tel" to "IN", "ja" to "JP", "jpn" to "JP", "ko" to "KR", "kor" to "KR", "zh" to "CN",
        "chi" to "CN", "zho" to "CN", "tr" to "TR", "tur" to "TR", "ar" to "SA", "ara" to "SA", "sv" to "SE", "swe" to "SE",
        "no" to "NO", "nor" to "NO", "nb" to "NO", "da" to "DK", "dan" to "DK", "fi" to "FI", "fin" to "FI", "cs" to "CZ",
        "cze" to "CZ", "ces" to "CZ", "hu" to "HU", "hun" to "HU", "el" to "GR", "gre" to "GR", "ell" to "GR", "uk" to "UA", "ukr" to "UA",
    )

    /** A country code ("FR") as its flag emoji */
    fun flag(country: String): String = country.uppercase().map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")

    /** The flags (and "Multi") an add-on's text states, in order, each once */
    fun inText(text: String): List<String> {
        val out = LinkedHashSet<String>()
        flagRe.findAll(text).forEach { out += it.value }
        wordRe.findAll(text).forEach { m -> words[m.value]?.let { out += flag(it) } }
        if (out.isEmpty() && multiRe.containsMatchIn(text)) out += MULTI
        return out.toList()
    }

    /** An MKV's audio-track languages as flags ("fre", "en-US"); codes without a known country are left out */
    fun ofTracks(codes: List<String>): List<String> = codes.mapNotNull { c ->
        val base = c.substringBefore('-').lowercase()
        iso[base]?.let { flag(it) }
    }.distinct()

    /** A flag as the language it stands for: English-speaking, Spanish-speaking and like countries share one */
    private val sameTongue = listOf("US" to "GB", "AU" to "GB", "NZ" to "GB", "IE" to "GB", "BR" to "PT", "MX" to "ES", "AR" to "ES", "AT" to "DE")
        .associate { flag(it.first) to flag(it.second) }
    private val spoken by lazy { iso.values.map { flag(it) }.toSet() }

    /**
     * True when [flags] name languages and none of them is one of [wanted] (ISO codes: the show's original language,
     * the viewer's own). False when nothing is stated, when any flag is unfamiliar or says several, or when [wanted] has none we know.
     */
    fun otherThan(flags: List<String>, wanted: List<String>): Boolean {
        val said = flags.map { sameTongue[it] ?: it }
        val want = ofTracks(wanted)
        return said.isNotEmpty() && want.isNotEmpty() && said.all { it in spoken } && said.none { it in want }
    }

    /** True when the text says it carries several audio languages */
    fun several(text: String) = multiRe.containsMatchIn(text) || dualRe.containsMatchIn(text)
    private val dualRe = Regex("""\bdual(?:[ ._-]?audio)?\b""", RegexOption.IGNORE_CASE)

    /** The source's own text first, then what its file adds; "Multi" dropped once real flags are known */
    fun merge(text: List<String>, file: List<String>): List<String> {
        val all = LinkedHashSet<String>().apply { addAll(text); addAll(file) }
        if (all.size > 1) all.remove(MULTI)
        return all.toList()
    }
}
