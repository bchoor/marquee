package com.notdxbi.dxbi.tv.marquee

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.notdxbi.dxbi.tv.BuildConfig
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Marquee's start page: Who's watching? (Bikram, 2026-12-04: "The profile checker should be for booting the app";
 * "After a successful startup of any profile, then it then moves to homepage"). It is the launcher's entry and the
 * root of the task. A profile picked opens Home; Home never decides whether to ask.
 *
 * clearTaskOnLaunch (manifest): opening Marquee from the TV's home screen while it runs in the background clears
 * the screens above this one, so every start lands here.
 *
 * Back here ends Marquee; opened from the menu's profile name ([SWITCH]) Back keeps the last profile instead.
 * A Play Next card that names its profile plays on it without asking; one without a profile asks first.
 */
class ProfilePickerActivity : AppCompatActivity() {
    private var gate: StartGate? = null
    private var shownNames = listOf<String>()
    private var picked = false
    private val switching get() = intent.getBooleanExtra(SWITCH, false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // no account yet: Home opens its sign-in
        if (!Api.signedIn) { startActivity(Intent(this, HomeActivity::class.java)); finish(); return }
        Play.catchUp()
        lifecycleScope.launch { DeadSources.pull() }
        // a Play Next card that names a profile this TV still has: straight to it
        val cardProfile = intent.takeIf { it.action == WatchNext.ACTION }?.getStringExtra(PROFILE)
        if (cardProfile != null && cardProfile in names()) { if (BuildConfig.DEBUG) android.util.Log.i(TAG, "play next on ${Plugins.profileLabel(cardProfile)}"); open(cardProfile); return }
        ask()
    }

    /** Back on screen from the TV's home screen (clearTaskOnLaunch removed Home): Who's watching? again */
    override fun onRestart() {
        super.onRestart()
        if (!Api.signedIn) return
        intent = Intent(Intent.ACTION_MAIN)
        ask()
    }

    private fun names() = listOf("") + Plugins.profiles

    /** Who's watching? with the profiles known now; the household's and the Nuvio account's are pulled meanwhile */
    private fun ask() {
        picked = false
        val root = FrameLayout(this)
        setContentView(root)
        val g = StartGate(this)
        gate = g
        root.addView(g.view, match())
        show()
        if (BuildConfig.DEBUG) android.util.Log.i(TAG, "start page: Who's watching? switching=$switching")
        lifecycleScope.launch {
            withTimeoutOrNull(3_000) { Household.pull() }
            if (Nuvio.signedIn) withTimeoutOrNull(3_000) { try { Nuvio.pullProfiles() } catch (_: Exception) { } }
            // the household's profiles changed meanwhile: Who's watching? shows them
            if (gate === g && !picked && !g.pinShown && names().map { Plugins.profileLabel(it) } != shownNames) show()
        }
    }

    private fun show() {
        val g = gate ?: return
        shownNames = g.showPicker(names(), Plugins.profile, { n -> pick(n) }) { ProfileUi.manage(this) { show() } }
    }

    /** A profile picked: the loading screen in its colour while its own sign-ins arrive, then Home */
    private fun pick(name: String) {
        if (picked) return
        picked = true
        if (BuildConfig.DEBUG) android.util.Log.i(TAG, "picked ${Plugins.profileLabel(name)}")
        gate?.release(name)
        open(name)
    }

    private fun open(name: String) {
        Plugins.useProfile(name)
        val card = intent.takeIf { it.action == WatchNext.ACTION }
        lifecycleScope.launch {
            // the profile's own Jellyfin sign-in and Marquee server from the Nuvio account, before Home's rows load
            if (Nuvio.signedIn) withTimeoutOrNull(3_000) { try { NuvioSync.pull() } catch (_: Exception) { false } }
            startActivity(Intent(this@ProfilePickerActivity, HomeActivity::class.java))
            when {
                // a Play Next card: that title's page, playing where it stopped
                card != null -> card.getStringExtra("id")?.takeIf { it.isNotEmpty() }?.let { id ->
                    Session.open(this@ProfilePickerActivity, Item(id, card.getStringExtra("type").orEmpty(), card.getStringExtra("name").orEmpty(),
                        card.getStringExtra("poster").orEmpty(), card.getStringExtra("background").orEmpty(), card.getStringExtra("description").orEmpty(),
                        card.getStringExtra("year").orEmpty(), videoId = card.getStringExtra("videoId").orEmpty()), autoplay = true)
                }
                // the app died mid-video: straight back into that video
                else -> Play.resumeInterrupted(this@ProfilePickerActivity)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val g = gate
        if (event.keyCode == KeyEvent.KEYCODE_BACK && g != null && !picked) {
            if (event.action == KeyEvent.ACTION_UP) when {
                g.pinShown -> g.closePin()
                // opened from the menu: Back keeps the profile it had
                switching -> pick(Plugins.profile)
                // the start page: Back ends Marquee (Bikram's card, 2026-12-04: "Exit Marquee")
                else -> { if (BuildConfig.DEBUG) android.util.Log.i(TAG, "back on the start page: exit"); quitMarquee() }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val TAG = "MarqueeProfile"
        /** Opened from the menu's profile name: Back keeps the last profile */
        const val SWITCH = "switch"
        /** On a Play Next card: the profile it was watched on */
        const val PROFILE = "profile"
    }
}
