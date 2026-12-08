package com.notdxbi.dxbi.tv.marquee

/**
 * The download that works by an *arr's own id for the thing (a sports event in sportlib, an episode in showlib), as
 * the title page drives it: find that id, list its releases, send one, follow it, stop it. A film (movielib) is not
 * one of these: it keeps its own TMDB path in the page. sportlib and showlib answer the same server shapes, so the
 * cards, filter and progress line are the film Download's own.
 */
interface Arr {
    /** The name on the Download card and in its messages */
    val label: String
    /** Whether this build and server can download through it */
    val enabled: Boolean
    /** Where a download lands, for the Download panel (Bikram, 2026-12-07: "where is it getting downloaded to?") */
    val destination: String
    /** What the thing is called in "<label> has no releases for this ___ yet" */
    val noun: String

    /** The *arr's own item for the page's title, [key] naming it (a replay's day, an episode's video id); null when it has none */
    suspend fun find(item: Item, key: String): Found?
    /** The releases from every indexer, as sources (a search asks every indexer live: up to a minute or more) */
    suspend fun releases(id: Int): List<Source>
    /** Sends that exact release to the *arr's download client */
    suspend fun grab(id: Int, s: Source)
    /** Where a sent item is, as the film Download's line; done once the file is imported */
    suspend fun progress(id: Int): movielib.Progress
    /** Stops the item's download; false when nothing was queued */
    suspend fun cancel(id: Int): Boolean

    /** An *arr's item: its id there, whether it has its file, and (sportlib) where that file is */
    class Found(val id: Int, val title: String, val hasFile: Boolean, val filePath: String = "")
}
