package dev.icaruslab.marquee

import android.content.Context

/** The installed version name ("0.2.111"), or "0" when it can't be read */
object BuildConfigVersion {
    fun name(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"
}
