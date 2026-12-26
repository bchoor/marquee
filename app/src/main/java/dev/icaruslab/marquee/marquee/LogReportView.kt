package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.concurrent.thread

/**
 * The report, shown in full before it goes or as an example of what goes. Up and Down read through it; past either
 * end the remote moves to the buttons.
 */
object LogReportView {
    fun show(a: Activity, close: String, send: (() -> Unit)? = null, failure: Diagnostics.Failure? = null, after: () -> Unit = {}) {
        thread(name = "LogReport") {
            val lines = LogReport.build(a.applicationContext, failure?.kind ?: Diagnostics.Kind.MANUAL, failure?.what ?: "")
            Handler(Looper.getMainLooper()).post { if (!a.isFinishing && !a.isDestroyed) dialog(a, lines, close, send, after) }
        }
    }

    private fun dialog(a: Activity, lines: List<String>, close: String, send: (() -> Unit)?, after: () -> Unit) {
        val list = scrollList(a).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = Lines(lines)
            setPadding(dp(20), dp(8), dp(20), 0)
            isFocusable = true
            setOnKeyListener { v, key, e ->
                val by = when (key) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
                val reads = by != 0 && v.canScrollVertically(by)
                if (reads && e.action == KeyEvent.ACTION_DOWN) scrollBy(0, by * height / 3)
                reads
            }
        }
        AlertDialog.Builder(a)
            .setTitle("What gets sent")
            .setView(list)
            .setNegativeButton(close, null)
            .apply { if (send != null) setPositiveButton("Send") { _, _ -> send() } }
            .setOnDismissListener { after() }
            .show()
        list.requestFocus()
    }

    private class Lines(private val lines: List<String>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = lines.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            object : RecyclerView.ViewHolder(parent.context.label(sizeSp = 11f, color = Ui.MUTED, lines = 0)) {}
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as TextView).text = lines[position]
        }
    }
}
