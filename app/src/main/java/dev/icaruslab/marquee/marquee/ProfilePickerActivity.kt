package dev.icaruslab.marquee.marquee

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import dev.icaruslab.marquee.BuildConfig
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Marquee's start page, Who's watching?.
 * The launcher's entry and the task's root: a pick opens Home; Back ends Marquee ([SWITCH], from the menu: keeps the
 * last profile). A Play Next card that names its profile plays on it without asking.
 */
class ProfilePickerActivity : AppCompatActivity() {
    private lateinit var gate: StartGate
    private var picked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // nobody signed in:
        // the chooser at once, no Who's watching?; debug builds show the preview unless "testSignedOut"
        if (!Api.signedIn && !BuildConfig.PLAY && (!Api.preview || intent.hasExtra("testSignedOut"))) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish(); return
        }
        gate = StartGate(this)
        setContentView(FrameLayout(this).apply { addView(gate.view, match()) })
        Play.catchUp()
        intent.takeIf { it.action == WatchNext.ACTION }?.getStringExtra(PROFILE)?.takeIf { it in names() }?.let { open(it); return }
        show()
        // the household's and the Nuvio account's profiles as they are now: Who's watching? shows them if they changed
        val shown = names()
        lifecycleScope.launch {
            withTimeoutOrNull(3_000) { Household.pull() }
            if (Nuvio.signedIn) withTimeoutOrNull(3_000) { try { Nuvio.pullProfiles() } catch (err: Exception) { LogFile.failed("ProfilePickerActivity.onCreate", err) } } // why: profiles not reachable: the kept list is shown
            if (Api.authKey != null) withTimeoutOrNull(3_000) { try { Api.pullStremioProfiles() } catch (err: Exception) { LogFile.failed("ProfilePickerActivity.onCreate", err) } } // why: profiles not reachable: the kept list is shown
            DeadSources.pull()
            PrefsSync.profiles()
            // drawn again only when the list changed, with the remote kept on the profile it is on
            if (!picked && !gate.pinShown && names() != shown) show(gate.focusedProfile()?.takeIf { it in names() } ?: Extensions.profile)
        }
    }

    private fun names() = listOf("") + Extensions.profiles
    private fun show(current: String = Extensions.profile): List<String> = gate.showPicker(names(), current, { open(it) }) { ProfileUi.manage(this) { show() } }

    /** A profile picked: its own sign-ins from the Nuvio account, then Home, then a Play Next card's title or a video cut off by a crash */
    private fun open(name: String) {
        if (picked) return
        picked = true
        Extensions.useProfile(name)
        gate.release(name)
        lifecycleScope.launch {
            if (Nuvio.signedIn) withTimeoutOrNull(3_000) { try { NuvioSync.pull() } catch (err: Exception) { LogFile.failed("ProfilePickerActivity.open", err); false } } // why: not reachable: the profile opens with its kept settings
            // this profile's favourites, recents and settings from the server (none, or down: this TV's own)
            withTimeoutOrNull(3_000) { PrefsSync.pull() }
            startActivity(Intent(this@ProfilePickerActivity, HomeActivity::class.java))
            val c = intent.takeIf { it.action == WatchNext.ACTION }
            if (c == null) Play.resumeInterrupted(this@ProfilePickerActivity)
            else Session.open(this@ProfilePickerActivity, Item(c.getStringExtra("id").orEmpty(), c.getStringExtra("type").orEmpty(), c.getStringExtra("name").orEmpty(),
                c.getStringExtra("poster").orEmpty(), c.getStringExtra("background").orEmpty(), c.getStringExtra("description").orEmpty(),
                c.getStringExtra("year").orEmpty(), videoId = c.getStringExtra("videoId").orEmpty()), autoplay = true)
        }
    }

    /** Back on screen with nothing above it (Home closed without ending Marquee): the picker again */
    override fun onRestart() { super.onRestart(); intent = Intent(Intent.ACTION_MAIN); recreate() }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK || picked) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) when {
            gate.pinShown -> gate.closePin()
            intent.getBooleanExtra(SWITCH, false) -> open(Extensions.profile)
            else -> quitMarquee()
        }
        return true
    }

    companion object {
        /** Opened from the menu's profile name: Back keeps the last profile */
        const val SWITCH = "switch"
        /** On a Play Next card: the profile it was watched on */
        const val PROFILE = "profile"
    }
}
