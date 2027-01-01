package dev.icaruslab.marquee.marquee

import android.content.Context

/** The Play build never updates itself (Google Play does that, and its policy forbids the rest): the Settings row stays hidden */
object Updater {
    const val available = false
    var onChange: (() -> Unit)? = null
    fun desc(): String = ""
    fun button(): String = ""
    fun reset() {}
    @Suppress("UNUSED_PARAMETER")
    fun press(context: Context) {}
}
