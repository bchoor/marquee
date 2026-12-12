// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

/**
 * How a skin draws the top of a title page (a show, an episode, a film). The page itself (its data, rows, sources
 * panel, buttons and keys) is the same for every skin: [dev.icaruslab.marquee.marquee.TitleActivity] reads and
 * parses everything off the main thread and only asks the skin how big and where. The defaults are Classic's.
 */
data class TitleLook(
    /** The poster beside the name (a show or an episode). Off: the name and lines use the column's whole width */
    val poster: Boolean = true,
    /** A film: its picture in a box with the name over it. Off: the name or logo sits on the page's own picture */
    val movieBanner: Boolean = true,
    /** The name, when there is no logo art (a show; an episode uses its smaller size) */
    val nameSp: Float = 28f,
    val episodeNameSp: Float = 22f,
    /** The logo art's box, in dp (an episode's is [logoHSmall] high) */
    val logoW: Int = 300,
    val logoH: Int = 52,
    val logoHSmall: Int = 34,
    /** The meta line's text size, and its language as a full name ("HINDI") instead of a code ("HI") */
    val metaSp: Float = 13f,
    val fullLanguage: Boolean = false,
    /** A show's description and cast line: size, lines and width in dp (0: the column's width) */
    val plotSp: Float = 11f,
    val plotLines: Int = 3,
    val plotW: Int = 250,
    /** A collection's head while open: its name, meta line and description (lines) */
    val collNameSp: Float = 26f,
    val collMetaSp: Float = 12f,
    val collDescSp: Float = 12f,
    val collDescLines: Int = 2,
    /**
     * The skin's own show and film page (mock "Matinee"): a hero with a big Resume button and the episode you're on,
     * a tab bar (Episodes or Sources, Similar titles, Cast, Trailers) whose tabs open over the page, the seasons on
     * the left in blocks of 100, and the sources only when asked for (Options, hold OK). Off: today's page.
     */
    val matinee: Boolean = false,
    /**
     * Where the parts of a [matinee] page sit, as rows (top to bottom) of cells (left to right). The remote moves by
     * this table alone (skin/README.md, "Rows and columns"): another order here is another layout and the keys follow.
     */
    val rows: List<List<TitlePart>> = emptyList(),
)

/** The parts of a title page a skin places in [TitleLook.rows]; what each one does is the app's, the same in every skin */
enum class TitlePart {
    /** The icon buttons (from the start, My List, watched, ratings, trailer) */
    BUTTONS,
    /** The big Resume or Play button and what it plays */
    PLAY,
    /** The tabs (Episodes or Sources, Similar titles, Cast): the remote coming in opens the one it lands on, leaving upward closes it */
    TABS,
    /** A show's seasons */
    SEASONS,
    /** The open tab's list: episodes, films, similar titles, cast */
    LIST,
    /** The sources and their filter line: coming in slides them in, leaving slides them back */
    SOURCES,
}
