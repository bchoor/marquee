package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pairs this TV with its Marquee server: shows a short code, and the server's owner approves it on the
 * server's admin page. The token then arrives by itself. [done] runs after a successful pairing.
 */
fun <A> A.showPairDialog(done: () -> Unit = {}) where A : Activity, A : LifecycleOwner {
    val act = this
    var job: Job? = null
    val dialog = AlertDialog.Builder(act)
        .setTitle("Pair with your server")
        .setMessage("Asking the server for a code…")
        .setNegativeButton("Cancel", null)
        .setOnDismissListener { job?.cancel() }
        .show()
    job = lifecycleScope.launch {
        val (id, code) = MarqueeServer.pairStart() ?: run { dialog.setMessage("The server didn't answer. Check its address and try again."); return@launch }
        dialog.setMessage("Approve $code on the server's admin page (TVs).\n\n$code")
        val end = System.currentTimeMillis() + 10 * 60_000L
        while (System.currentTimeMillis() < end) {
            delay(2_000)
            when (MarqueeServer.pairPoll(id)) {
                "approved" -> { dialog.dismiss(); Toast.makeText(act, "Paired with your server", Toast.LENGTH_SHORT).show(); done(); return@launch }
                "denied" -> { dialog.setMessage("The server's owner didn't approve this TV."); return@launch }
                "gone" -> break
            }
        }
        dialog.setMessage("That code ran out. Open Pair again for a new one.")
    }
}
