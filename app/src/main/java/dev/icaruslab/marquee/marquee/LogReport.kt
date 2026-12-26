package dev.icaruslab.marquee.marquee

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import dev.icaruslab.marquee.BuildConfig
import java.io.File
import java.util.TimeZone

/**
 * The report a viewer can send for a bug: this TV's model and video decoders, then the log's lines about the app
 * itself, playback and scrub pictures, trimmed to what helps explain a failure. Only those tags are taken, and titles, searches, account names, addresses and
 * keys are left out, so what the viewer reads on screen is all that leaves the TV. Reads files: never on the screen thread.
 */
object LogReport {
    private val TAGS = setOf("MarqueeLog", "MarqueeFail", "AndroidRuntime", SourceReads.TAG, dev.icaruslab.marquee.FastIndex.TAG)
    private const val STEPS = 15
    private const val MANUAL_STEPS = 25
    private const val HISTORY = 5
    private const val CRASH_LINES = 30
    private val DIGITS = Regex("""\d+""")
    private val FAILURES = listOf("cannot:", "failed:", "images failed", "skipped:")
    private val CHATTER = listOf("scrubbing rows:", "waiting:", "free:", "held:", "pictures ", "made spot")
    private val VIDEO = listOf("video/avc", "video/hevc", "video/dolby-vision", "video/av01", "video/x-vnd.on2.vp9")

    private val ENTRY = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d)\.\d{3} \d+ \d+ ([VDIWEA]) ([^:]+): (.*)$""")
    private val URL = Regex("""\b[a-z][a-z0-9+.\-]*://\S+|magnet:\S+""", RegexOption.IGNORE_CASE)
    private val MAIL = Regex("""\S+@\S+\.\S+""")
    private val HOST = Regex("""\b(host|stopped reading:) \S+""")
    private val IP = Regex("""\b\d{1,3}(\.\d{1,3}){3}(:\d+)?\b""")
    private val DOMAIN = Regex("""\b([a-z0-9\-]+\.)+(com|net|org|io|dev|tv|app|me|co|xyz|cc|info|lan|local|to|link|top|site|online|cloud|pro)\b(:\d+)?""")
    /** A long run of letters with digits in it: a key, a token or a file's hash */
    private val KEY = Regex("""\b(?=[A-Za-z_\-]*\d)[A-Za-z0-9_\-]{24,}\b""")

    /**
     * The report for one failure: the device, what failed and why, the steps just before it, and whether it happened
     * before. Lines that have nothing to do with it stay out. [Diagnostics.Kind.MANUAL] takes the latest failure.
     */
    fun build(context: Context, kind: Diagnostics.Kind = Diagnostics.Kind.MANUAL, what: String = ""): List<String> {
        val all = entries(context)
        val at = all.indexOfLast { e ->
            when (kind) {
                Diagnostics.Kind.PLAYER -> e.playbackError
                Diagnostics.Kind.THUMBNAILS -> e.thumbnailFailure
                Diagnostics.Kind.CRASH -> e.crash
                Diagnostics.Kind.ERROR -> e.tag == "MarqueeFail" && e.text == what
                Diagnostics.Kind.MANUAL -> e.playbackError || e.thumbnailFailure || e.crash
            }
        }
        val failed = all.getOrNull(at)
        // a player error is several lines, the cause among them
        val cause = if (failed?.playbackError != true) null else all.subList(maxOf(0, at - 8), at).lastOrNull { it.text.startsWith("player cause:") }
        val decoding = failed?.thumbnailFailure == true || cause?.text?.contains("DECOD") == true || failed?.text?.contains("decod") == true
        val out = header(context, decoding).toMutableList()
        out += ""
        if (failed == null) {
            out += "No failure in the log. The last steps:"
            out += written(steps(all, all.size, MANUAL_STEPS))
            return out
        }
        out += "What failed:"
        out += written(listOfNotNull(cause, failed)).take(CRASH_LINES)
        history(all, at)?.let { out += it }
        out += "Steps before it:"
        out += written(steps(all, at, STEPS).filter { it !== cause })
        return out
    }

    /** The last [most] steps before [at] in the same run of the app: screens, playback and the picture maker */
    private fun steps(all: List<Entry>, at: Int, most: Int): List<Entry> {
        val out = ArrayDeque<Entry>()
        for (i in at - 1 downTo 0) {
            val e = all[i]
            if (e.step) {
                val after = out.firstOrNull()
                if (after != null && after.same == e.same) { after.count++ } else out.addFirst(e)
            }
            if (e.starts || out.size >= most) break
        }
        return out
    }

    /** One line that keeps a pattern in view: how often this failed before, and where in the video it struck */
    private fun history(all: List<Entry>, at: Int): String? {
        val kind = all[at].same.replace(DIGITS, "#")
        val before = (0 until at).filter { all[it].same.replace(DIGITS, "#") == kind }
        if (before.isEmpty()) return null
        // a burst within one minute reads as one time
        val times = before.map { i ->
            val stop = all.subList(maxOf(0, i - 4), i).lastOrNull { it.stop }
            all[i].time.dropLast(3) + (stop?.let { " at " + it.text.removePrefix("playback stop at ") } ?: "")
        }.distinct().takeLast(HISTORY).joinToString("; ")
        return "Same failure ${before.size} time${if (before.size > 1) "s" else ""} before: $times"
    }

    private fun header(context: Context, decoders: Boolean): List<String> {
        val memory = ActivityManager.MemoryInfo().also { (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
        val out = mutableListOf(
            "Marquee ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), chip ${Build.HARDWARE}",
            "Android ${Build.VERSION.RELEASE}, sdk ${Build.VERSION.SDK_INT}, ${Build.SUPPORTED_ABIS.joinToString()}",
            "Memory ${memory.totalMem shr 20} MB, ${memory.availMem shr 20} MB free",
            "Times are the TV's, ${TimeZone.getDefault().id}",
        )
        if (!decoders) return out
        out += listOf("", "Video decoders")
        for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
            if (info.isEncoder) continue
            for (type in info.supportedTypes.filter { t -> VIDEO.any { it.equals(t, ignoreCase = true) } }) {
                out += try {
                    val caps = info.getCapabilitiesForType(type)
                    val video = caps.videoCapabilities
                    "${info.name} $type up to ${video?.supportedWidths?.upper}x${video?.supportedHeights?.upper}, ${caps.maxSupportedInstances} at once, " +
                        "profiles ${caps.profileLevels.map { it.profile }.distinct().joinToString()}"
                } catch (err: Exception) { LogFile.failed("LogReport.decoder", err); "${info.name} $type" } // why: a decoder that will not describe itself is still listed
            }
        }
        return out
    }

    private class Entry(val time: String, val level: String, val tag: String, val text: String) {
        val trace = mutableListOf<String>()
        /** How often the same line came in a row */
        var count = 1
        val same get() = "$level $tag $text"
        val starts get() = tag == "MarqueeLog" && text.startsWith("start v")
        val crash get() = tag == "AndroidRuntime"
        val playbackError get() = text.startsWith("player error") || text.startsWith("player ERROR") || text.startsWith("live player error")
        val thumbnailFailure get() = tag == SourceReads.TAG && FAILURES.any(text::startsWith)
        val stop get() = tag == "MarqueeLog" && text.startsWith("playback stop ")
        /** A line that says what the app was doing; warnings and the maker's running counts are not */
        val step get() = tag != "MarqueeFail" && !crash && CHATTER.none(text::startsWith) && !(text.startsWith("screen ") && text.endsWith(" close"))
    }

    private fun written(entries: List<Entry>): List<String> = entries.flatMap { e ->
        val again = if (e.count > 1) " (${e.count} times)" else ""
        listOf("${e.time} ${e.level} ${e.tag}: ${e.text}$again") + e.trace
    }

    /** Every line of the report's tags in the log, oldest first, already cleaned */
    private fun entries(context: Context): List<Entry> {
        val folder = context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")
        val kept = mutableListOf<Entry>()
        for (name in listOf("marquee.log.4", "marquee.log.3", "marquee.log.2", "marquee.log.1", "marquee.log")) {
            val file = File(folder, name)
            if (!file.isFile) continue
            var open: Entry? = null
            file.forEachLine { raw ->
                val match = ENTRY.matchEntire(raw)
                if (match != null) {
                    val (time, level, tag, text) = match.destructured
                    open = if (tag in TAGS && level != "D" && level != "V") Entry(time, level, tag, clean(tag, text)).also { kept += it } else null
                } else open?.let {
                    // a stack trace: its frames, and each cause's kind without its message
                    val line = raw.trim()
                    if (line.startsWith("at ")) it.trace += "    $line"
                    else if (line.startsWith("Caused by: ") || it.crash) it.trace += "  " + kind(line)
                }
            }
        }
        return kept
    }

    /** An exception line up to its message, which can hold a name or an address */
    private fun kind(line: String) =
        if (line.startsWith("Caused by: ")) "Caused by: " + line.removePrefix("Caused by: ").substringBefore(':') else line.substringBefore(':')

    private fun clean(tag: String, text: String): String {
        // playback lines name the title
        if (tag == "MarqueeLog" && text.startsWith("playback start ")) return "playback start from " + text.substringAfterLast(" from ", "?")
        if (tag == "MarqueeLog" && text.startsWith("playback resume ")) return "playback resume (after an interrupted run)"
        return text.replace(URL, "(address)").replace(MAIL, "(email)").replace(HOST) { it.groupValues[1] + " (hidden)" }
            .replace(IP, "(address)").replace(DOMAIN, "(address)").replace(KEY, "(key)")
    }
}
