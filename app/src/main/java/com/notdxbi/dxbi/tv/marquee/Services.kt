package com.notdxbi.dxbi.tv.marquee

/**
 * Hub (Bikram, 2026-12-03): the streaming services the add-ons have catalogs for, each with its own page. A catalog
 * belongs to a service when its name starts with one of the service's names ("Netflix", "HBO Max"…); the rest stay
 * on Movies and Shows.
 */
object Services {
    /** The name shown, then the other names add-ons give it */
    private val KNOWN = listOf(
        listOf("Netflix"),
        listOf("HBO Max", "Max", "HBO"),
        listOf("Disney+", "Disney Plus"),
        listOf("Hulu"),
        listOf("Prime Video", "Amazon Prime"),
        listOf("Apple TV+", "Apple TV Plus", "Apple TV"),
        listOf("Paramount+", "Paramount Plus"),
        listOf("Peacock"),
        listOf("Discovery+", "Discovery Plus"),
        listOf("Starz"),
        listOf("Showtime"),
        listOf("Crunchyroll"),
    )

    /** The service a catalog of this name belongs to ("Netflix", "HBO Max"…), null when none */
    fun of(catalog: String): String? {
        val n = catalog.trim().lowercase()
        return KNOWN.firstOrNull { names ->
            names.any { a -> val w = a.lowercase(); n == w || n.startsWith("$w ") || n.startsWith("$w:") || n.startsWith("$w -") }
        }?.first()
    }

    /** The same service under another name: a plugin named "Hulu" joins Hulu's page */
    fun same(a: String, b: String) = (of(a) ?: a).equals(of(b) ?: b, ignoreCase = true)
}
