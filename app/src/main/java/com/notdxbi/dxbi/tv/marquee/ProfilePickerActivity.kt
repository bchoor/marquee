package com.notdxbi.dxbi.tv.marquee

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity

/**
 * Marquee's start page, Who's watching? (Bikram, 2026-12-04: "The profile checker should be for booting the app").
 * The launcher's entry and the task's root: a pick opens Home; Back ends Marquee.
 */
class ProfilePickerActivity : AppCompatActivity() {
    private lateinit var gate: StartGate

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gate = StartGate(this)
        setContentView(FrameLayout(this).apply { addView(gate.view, match()) })
        gate.showPicker(listOf("") + Plugins.profiles, Plugins.profile, { name ->
            Plugins.useProfile(name)
            startActivity(Intent(this, HomeActivity::class.java))
        }) { ProfileUi.manage(this) { recreate() } }
    }

    /** Back on screen after a launch from the TV's home screen (clearTaskOnLaunch removed Home): the picker again */
    override fun onRestart() { super.onRestart(); recreate() }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) { if (gate.pinShown) gate.closePin() else quitMarquee() }
        return true
    }
}
