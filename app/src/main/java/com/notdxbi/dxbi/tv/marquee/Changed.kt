package com.notdxbi.dxbi.tv.marquee

/**
 * One counter for the state several screens show (DOWN marks, watch progress and watched, My List and the library,
 * the household, what is playing). Whatever changes that state on this TV bumps it; a screen coming back into view
 * repaints only when the counter moved since it last drew (Bikram, 2026-12-04: "only redrawing when there's a need
 * to redraw"). In memory only: no reads, no timers.
 */
object Changed {
    @Volatile var version = 0L
        private set

    @Synchronized fun bump() { version++ }
}
