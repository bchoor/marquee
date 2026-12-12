// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

/**
 * How a skin draws Search. The data (add-on search, people, collections, recent searches) is the same for every
 * skin: [dev.icaruslab.marquee.marquee.SearchActivity] reads it off the main thread. The defaults are Classic's.
 */
data class SearchLook(
    /**
     * The Modern page: the app's own letter keyboard and suggestions down the left while you type, tabs on the
     * page line (All, Movies, Shows, Collections, each with its count), and the results searched as you type.
     * Off: Android's search box and the TV's keyboard, results on OK.
     */
    val matinee: Boolean = false,
)
