package com.notdxbi.dxbi.tv.marquee

import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil3.asDrawable
import coil3.request.transformations
import com.notdxbi.dxbi.tv.BuildConfig
import kotlinx.coroutines.launch

/**
 * Profiles on screen, all stock dialogs: "Who's watching?" (the side menu's profile) and a Nuvio profile's PIN.
 * Profiles come from the signed-in accounts and are managed there (nuvio.tv), never on the TV.
 */
object ProfileUi {
    /** "Who's watching?": the stock list; a different profile reloads the screen for it */
    fun picker(act: AppCompatActivity) {
        val names = listOf("") + Plugins.profiles
        val now = names.indexOf(Plugins.profile).coerceAtLeast(0)
        Trakt.refreshAvatars(names)
        AlertDialog.Builder(act)
            .setTitle("Who's watching?")
            .setSingleChoiceItems(rows(act, names), now) { d, i ->
                d.dismiss()
                if (names[i] != Plugins.profile) unlock(act, names[i]) { Plugins.useProfile(names[i]); Session.addons = emptyList(); act.recreate() }
            }
            .show()
    }

    /** One stock row per profile with its picture (a letter in a ring when it has none) and its account */
    private fun rows(act: AppCompatActivity, names: List<String>): ArrayAdapter<String> {
        val size = (40 * act.resources.displayMetrics.density).toInt()
        val pad = (16 * act.resources.displayMetrics.density).toInt()
        val text = names.map { Plugins.profileLabel(it) + " · " + Plugins.accountLabel(it) }
        return object : ArrayAdapter<String>(act, android.R.layout.select_dialog_singlechoice, text) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).also { tv ->
                    val label = Plugins.profileLabel(names[position])
                    fun show(d: android.graphics.drawable.Drawable) { d.setBounds(0, 0, size, size); tv.setCompoundDrawablesRelative(d, null, tv.compoundDrawablesRelative[2], null) }
                    tv.compoundDrawablePadding = pad
                    tv.tag = label
                    avatar(act, names[position], size, { tv.tag == label }) { show(it) }
                }
        }
    }

    /**
     * A Nuvio profile locked with a PIN asks for it (a stock dialog, digits only) before [open] runs; Nuvio checks it.
     * Any other profile opens at once.
     */
    fun unlock(act: AppCompatActivity, name: String, open: () -> Unit) {
        if (!Nuvio.locked(name)) { open(); return }
        val field = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
        }
        val box = android.widget.FrameLayout(act).apply { val p = act.dp(24); setPadding(p, act.dp(8), p, 0); addView(field) }
        val d = AlertDialog.Builder(act)
            .setTitle("${Plugins.profileLabel(name)}: enter PIN")
            .setView(box)
            .setPositiveButton("Open", null)
            .setNegativeButton("Cancel", null)
            .create()
        fun check() {
            val pin = field.text.toString()
            if (pin.isEmpty()) return
            act.lifecycleScope.launch {
                val wrong = try { Nuvio.checkPin(name, pin) } catch (e: Exception) { "Couldn't check the PIN (${e.message})" }
                if (BuildConfig.DEBUG) android.util.Log.i("MarqueeProfile", "pin ${Plugins.profileLabel(name)}: ${wrong ?: "ok"}")
                if (wrong == null) { d.dismiss(); open() }
                else { field.text.clear(); Toast.makeText(act, wrong, Toast.LENGTH_SHORT).show() }
            }
        }
        d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { check() }; field.requestFocus() }
        field.setOnEditorActionListener { _, _, _ -> check(); true }
        d.show()
    }

    /** A profile's picture: the letter in a ring at once, then its Trakt picture (round) when it has one and [still] holds */
    fun avatar(act: AppCompatActivity, name: String, size: Int, still: () -> Boolean, show: (android.graphics.drawable.Drawable) -> Unit) {
        val label = Plugins.profileLabel(name)
        show(LetterIcon(label, act))
        // a Nuvio account's profile shows its Nuvio picture; else its Trakt one
        val url = Nuvio.avatar(name).ifEmpty { Trakt.avatar(name) }
        // debug: what the card or row shows, for tools/screens/tests/accounts.sh and nuvio-account.sh
        if (BuildConfig.DEBUG) android.util.Log.i("MarqueeProfile", "avatar $label: ${if (url.isEmpty()) "letter" else "picture"}")
        if (url.isEmpty()) return
        coil3.SingletonImageLoader.get(act).enqueue(coil3.request.ImageRequest.Builder(act).data(url).size(size)
            .transformations(coil3.transform.CircleCropTransformation())
            .target(onSuccess = { img -> if (still()) show(img.asDrawable(act.resources)) }).build())
    }
}
