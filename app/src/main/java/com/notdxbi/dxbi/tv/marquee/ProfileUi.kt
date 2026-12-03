package com.notdxbi.dxbi.tv.marquee

import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.content.Intent
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil3.asDrawable
import coil3.request.transformations
import com.notdxbi.dxbi.tv.BuildConfig
import kotlinx.coroutines.launch

/**
 * Profiles on screen, all stock dialogs: "Who's watching?" (the side menu's profile), a Nuvio profile's PIN, and
 * Manage profiles (from Who's watching?): the accounts, and the Nuvio account's profiles (add, rename, remove).
 * Profiles come only from the signed-in accounts: a change is made on the account, never kept on the TV alone.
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
            .setNeutralButton("Manage profiles") { _, _ -> manage(act) { act.recreate() } }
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

    /** Manage profiles: the two accounts (sign in, or Settings to sign out), then the Nuvio profiles; [done] runs when it closes */
    fun manage(act: AppCompatActivity, done: () -> Unit = {}) {
        val nuvio = Nuvio.profiles
        val items = listOf(
            "Nuvio account · " + if (Nuvio.signedIn) Nuvio.email.ifEmpty { "signed in" } else "Sign in",
            "Stremio account · " + if (Api.authKey != null) "signed in" else "Sign in",
        ) + nuvio.map { it.name + " · Nuvio profile" }
        if (BuildConfig.DEBUG) android.util.Log.i("MarqueeProfile", "manage rows: " + items.joinToString(" | "))
        val d = AlertDialog.Builder(act)
            .setTitle("Manage profiles")
            .setItems(items.toTypedArray()) { _, i ->
                when (i) {
                    0 -> act.startActivity(Intent(act, if (Nuvio.signedIn) SettingsActivity::class.java else NuvioLoginActivity::class.java))
                    1 -> act.startActivity(Intent(act, if (Api.authKey != null) SettingsActivity::class.java else LoginActivity::class.java))
                    else -> one(act, nuvio[i - 2].key, done)
                }
            }
            .setNegativeButton("Close") { _, _ -> done() }
            .setOnCancelListener { done() }
        if (Nuvio.signedIn) d.setPositiveButton("Add profile") { _, _ -> add(act, done) }
        d.show()
    }

    /** One Nuvio profile: rename, remove (never the account's first) */
    private fun one(act: AppCompatActivity, key: String, done: () -> Unit) {
        val items = listOfNotNull("Rename", if (key.isEmpty()) null else "Remove profile")
        AlertDialog.Builder(act)
            .setTitle(Plugins.profileLabel(key))
            .setItems(items.toTypedArray()) { _, i -> if (items[i] == "Rename") rename(act, key, done) else remove(act, key, done) }
            .setNegativeButton("Back") { _, _ -> manage(act, done) }
            .setOnCancelListener { manage(act, done) }
            .show()
    }

    private fun field(act: AppCompatActivity, value: String) = EditText(act).apply {
        setText(value); hint = "Name"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        // the dialog stays in sight while typing (no full-screen keyboard), and Done on the keyboard saves
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI; isSingleLine = true; setSelectAllOnFocus(true)
    }

    /** Done on the keyboard presses the dialog's own button */
    private fun AlertDialog.doneSaves(f: EditText): AlertDialog = also { d ->
        f.setOnEditorActionListener { _, _, _ -> d.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick(); true }
        d.setOnShowListener { f.requestFocus() }
    }

    private fun box(act: AppCompatActivity, f: EditText) = LinearLayout(act).apply { setPadding(act.dp(20), act.dp(8), act.dp(20), 0); addView(f) }

    /** Runs a change on the Nuvio account, then Manage profiles again with the account's profiles as they are now */
    private fun save(act: AppCompatActivity, done: () -> Unit, change: suspend () -> Unit) {
        act.lifecycleScope.launch {
            try { change() } catch (e: Exception) { Toast.makeText(act, "Nuvio didn't take the change (${e.message})", Toast.LENGTH_LONG).show() }
            (act as? PageActivity)?.refreshMenu()
            manage(act, done)
        }
    }

    private fun add(act: AppCompatActivity, done: () -> Unit) {
        val f = field(act, "")
        AlertDialog.Builder(act).setTitle("Add profile").setView(box(act, f))
            .setPositiveButton("Add") { _, _ ->
                val n = f.text.toString().trim().take(32)
                if (n.isEmpty() || Nuvio.profiles.any { it.name.equals(n, true) }) { Toast.makeText(act, "Pick a name that isn't taken", Toast.LENGTH_SHORT).show(); manage(act, done) }
                else save(act, done) { Nuvio.addProfile(n) }
            }
            .setNegativeButton("Cancel") { _, _ -> manage(act, done) }.setOnCancelListener { manage(act, done) }.create().doneSaves(f).show()
    }

    private fun rename(act: AppCompatActivity, key: String, done: () -> Unit) {
        val f = field(act, Plugins.profileLabel(key))
        AlertDialog.Builder(act).setTitle("Rename").setView(box(act, f))
            .setPositiveButton("Save") { _, _ ->
                val n = f.text.toString().trim().take(32)
                if (n.isEmpty() || n == Plugins.profileLabel(key)) manage(act, done) else save(act, done) { Nuvio.renameProfile(key, n) }
            }
            .setNegativeButton("Cancel") { _, _ -> manage(act, done) }.setOnCancelListener { manage(act, done) }.create().doneSaves(f).show()
    }

    private fun remove(act: AppCompatActivity, key: String, done: () -> Unit) {
        AlertDialog.Builder(act).setTitle("Remove ${Plugins.profileLabel(key)}?")
            .setMessage("It is removed from the Nuvio account, on every device.")
            .setPositiveButton("Remove") { _, _ -> save(act, done) { Nuvio.removeProfile(key) } }
            .setNegativeButton("Cancel") { _, _ -> manage(act, done) }.setOnCancelListener { manage(act, done) }.show()
    }
}
