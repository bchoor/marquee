package dev.icaruslab.marquee.marquee

import dev.icaruslab.marquee.BuildConfig
import kotlinx.coroutines.runBlocking
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import timber.log.Timber

/**
 * A one-field page this TV serves on the home network while a dialog is open, so a phone (by the dialog's QR)
 * can type what the remote would: GET / shows the form, POST / hands the text to [take], which says why it's
 * wrong or null when it was taken. Stops with [close].
 */
class PhoneEntry(private val title: String, private val hint: String, private val take: suspend (String) -> String?) {
    private val socket = ServerSocket(0)
    @Volatile private var open = true

    /** The page's address on the home network (null when the TV has no network address) */
    val url: String? = lanAddress()?.let { "http://$it:${socket.localPort}/" }

    init {
        if (LogFile.debugLogging) Timber.tag("MarqueeQr").d("phone page port ${socket.localPort}, address ${if (url == null) "none" else "found"}")
        // why: a blocking socket server needs its own thread; close() ends the loop
        Thread {
            while (open) {
                val c = try { socket.accept() } catch (_: Exception) { break } // why: the socket closed: the phone page stops
                Thread { try { c.use { serve(it) } } catch (err: Exception) { LogFile.failed("PhoneEntry", err) } }.start() // why: one phone request failed; the page keeps serving
            }
        }.start()
    }

    fun close() { open = false; try { socket.close() } catch (_: Exception) {} } // why: cleanup: a failure to close changes nothing

    private fun serve(c: java.net.Socket) {
        c.soTimeout = 10_000
        val input = c.getInputStream().bufferedReader()
        val first = input.readLine() ?: return
        var length = 0
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toIntOrNull()?.coerceIn(0, 4096) ?: 0
        }
        val note = if (first.startsWith("POST ")) {
            val body = CharArray(length).let { b -> var n = 0; while (n < length) { val r = input.read(b, n, length - n); if (r < 0) break; n += r }; String(b, 0, n) }
            val text = body.split('&').firstOrNull { it.startsWith("value=") }?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") }?.trim().orEmpty()
            if (text.isEmpty()) "Type it first." else runBlocking { take(text) }?.let { "$it. Nothing was saved." } ?: "Saved on the TV. You can close this page."
        } else ""
        val page = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Marquee</title><style>body{font:18px sans-serif;margin:24px;background:#111;color:#eee}input,button{font:inherit;width:100%;box-sizing:border-box;padding:12px;margin-top:12px}</style></head>
<body><h2>${esc(title)}</h2><form method="post"><input name="value" placeholder="${esc(hint)}" autofocus autocapitalize="off" autocorrect="off">
<button>Save on the TV</button></form><p>${esc(note)}</p></body></html>"""
        val bytes = page.toByteArray()
        c.getOutputStream().apply {
            write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes); flush()
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun lanAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    } catch (err: Exception) { LogFile.failed("PhoneEntry.lanAddress", err); null } // why: no network address: the phone option is hidden
}
