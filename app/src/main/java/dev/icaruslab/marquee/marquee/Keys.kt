package dev.icaruslab.marquee.marquee

import dev.icaruslab.marquee.BuildConfig

/** Service keys baked in at build (CI secrets, masked in BuildConfig; app/build.gradle.kts maskedKey). The Trakt app is a public
 *  (PKCE) client, so no secret is built in: one is used only when a household types its own app's secret in Settings */
object Keys {
    private val mask = intArrayOf(0x5A, 0x13, 0xC7, 0x2E, 0x91, 0x6B, 0x3D, 0xE4)
    private fun open(a: IntArray) = String(ByteArray(a.size) { i -> (a[i] xor mask[i % mask.size]).toByte() })
    val tmdb by lazy { open(BuildConfig.K_TMDB) }
    val traktId by lazy { open(BuildConfig.K_TRAKT_ID) }
}
