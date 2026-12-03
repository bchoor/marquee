package com.notdxbi.dxbi.tv.marquee

import com.notdxbi.dxbi.tv.BuildConfig

/** Service keys baked in at build (CI secrets, masked in BuildConfig; app/build.gradle.kts maskedKey) */
object Keys {
    private val mask = intArrayOf(0x5A, 0x13, 0xC7, 0x2E, 0x91, 0x6B, 0x3D, 0xE4)
    private fun open(a: IntArray) = String(ByteArray(a.size) { i -> (a[i] xor mask[i % mask.size]).toByte() })
    val tmdb by lazy { open(BuildConfig.K_TMDB) }
    val omdb by lazy { open(BuildConfig.K_OMDB) }
    val traktId by lazy { open(BuildConfig.K_TRAKT_ID) }
    val traktSecret by lazy { open(BuildConfig.K_TRAKT_SECRET) }
}
