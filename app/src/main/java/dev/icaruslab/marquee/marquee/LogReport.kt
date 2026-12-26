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
 * itself, playback and scrub pictures. Only those tags are taken, and titles, searches, account names, addresses and
 * keys are left out, so what the viewer reads on screen is all that leaves the TV. Reads files: never on the screen thread.
 */
object LogReport {
    private val TAGS = setOf("MarqueeLog", "MarqueeFail", "AndroidRuntime", SourceReads.TAG, dev.icaruslab.marquee.FastIndex.TAG)
    private const val MAX_LINES = 1_500
    private val VIDEO = listOf("video/avc", "video/hevc", "video/dolby-vision", "video/av01", "video/x-vnd.on2.vp9")

    private val ENTRY = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d)\.\d{3} \d+ \d+ ([VDIWEA]) ([^:]+): (.*)$""")
    private val URL = Regex("""\b[a-z][a-z0-9+.\-]*://\S+|magnet:\S+""", RegexOption.IGNORE_CASE)
    private val MAIL = Regex("""\S+@\S+\.\S+""")
    private val HOST = Regex("""\b(host|stopped reading:) \S+""")
    private val IP = Regex("""\b\d{1,3}(\.\d{1,3}){3}(:\d+)?\b""")
    private val DOMAIN = Regex("""\b([a-z0-9\-]+\.)+(com|net|org|io|dev|tv|app|me|co|xyz|cc|info|lan|local|to|link|top|site|online|cloud|pro)\b(:\d+)?""")
    /** A long run of letters with digits in it: a key, a token or a file's hash */
    private val KEY = Regex("""\b(?=[A-Za-z_\-]*\d)[A-Za-z0-9_\-]{24,}\b""")

    fun build(context: Context): List<String> = header(context) + "" + lines(context)

    private fun header(context: Context): List<String> {
        val memory = ActivityManager.MemoryInfo().also { (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
        val out = mutableListOf(
            "Marquee ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), chip ${Build.HARDWARE}",
            "Android ${Build.VERSION.RELEASE}, sdk ${Build.VERSION.SDK_INT}, ${Build.SUPPORTED_ABIS.joinToString()}",
            "Memory ${memory.totalMem shr 20} MB, ${memory.availMem shr 20} MB free",
            "Times are the TV's, ${TimeZone.getDefault().id}",
            "",
            "Video decoders",
        )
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

    /** The newest [MAX_LINES] lines of the report's tags, oldest first */
    private fun lines(context: Context): List<String> {
        val folder = context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")
        val kept = ArrayDeque<String>()
        fun keep(line: String) { kept.addLast(line); if (kept.size > MAX_LINES) kept.removeFirst() }
        for (name in listOf("marquee.log.4", "marquee.log.3", "marquee.log.2", "marquee.log.1", "marquee.log")) {
            val file = File(folder, name)
            if (!file.isFile) continue
            var tag: String? = null
            file.forEachLine { raw ->
                val entry = ENTRY.matchEntire(raw)
                if (entry != null) {
                    val (time, level, name_, text) = entry.destructured
                    tag = name_.takeIf { it in TAGS && level != "D" && level != "V" }
                    tag?.let { keep("$time $level $it: ${clean(it, text)}") }
                } else if (tag != null) {
                    // a stack trace: its frames, and each cause's kind without its message
                    val line = raw.trim()
                    if (line.startsWith("at ")) keep("    $line")
                    else if (line.startsWith("Caused by: ") || tag == "AndroidRuntime") keep("  " + kind(line))
                }
            }
        }
        return kept.toList()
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
