package com.notdxbi.dxbi.tv.marquee

/**
 * The streaming services the add-ons have catalogs for: every service catalog is loaded for Movies and Shows (the
 * Hub page was removed, Bikram 2026-12-03). A catalog belongs to a service when its name starts with one of the
 * service's names ("Netflix", "HBO Max"…).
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
}
