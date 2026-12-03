package com.notdxbi.dxbi.tv.marquee

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.notdxbi.dxbi.tv.BuildConfig
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sign in to a Nuvio account, the same way as Stremio's: scan the code with a phone signed in to Nuvio and
 * approve it, or type the code at the address shown. "Use email and password" signs in by typing instead.
 */
class NuvioLoginActivity : AppCompatActivity() {
    private lateinit var qr: ImageView
    private lateinit var code: android.widget.TextView
    private lateinit var hint: android.widget.TextView
    private var polling: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BG)
            setPadding(dp(48), dp(32), dp(48), dp(32))
        }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(ImageView(this).apply { setImageResource(R.drawable.marquee_banner) }, LinearLayout.LayoutParams(dp(192), dp(108)).apply { bottomMargin = dp(20) })
        words.addView(label("Sign in to Nuvio", 28f, bold = true))
        hint = label("Getting a code from Nuvio…", 15f, Ui.MUTED, lines = 4)
        words.addView(hint, LinearLayout.LayoutParams(dp(380), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        code = label("····", 40f, Ui.ACCENT, bold = true).apply { letterSpacing = 0.3f }
        words.addView(code, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
        val email = pillButton(null, "Use email and password").apply { isFocusable = true; setOnClickListener { askEmail() } }
        // a Stremio account instead (or as well): its one profile and its add-ons
        val stremio = pillButton(null, "Use a Stremio account").apply { isFocusable = true; setOnClickListener { startActivity(Intent(this@NuvioLoginActivity, LoginActivity::class.java)) } }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; addView(email); addView(stremio, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(16) }) }
        words.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
        root.addView(words, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(56) })
        qr = ImageView(this).apply { setBackgroundColor(Color.WHITE); val p = dp(10); setPadding(p, p, p, p) }
        root.addView(qr, LinearLayout.LayoutParams(dp(260), dp(260)))
        setContentView(root)
        email.post { email.requestFocus() }
        newCode()
    }

    private fun newCode() {
        polling?.cancel()
        polling = lifecycleScope.launch {
            val nonce = java.util.UUID.randomUUID().toString()
            val c = try { Nuvio.startTvLogin(nonce) } catch (e: Exception) {
                hint.text = "Couldn't reach Nuvio (${e.message}). Trying again…"
                delay(5000); newCode(); return@launch
            }
            code.text = c.userCode
            hint.text = "Scan the code with your phone's camera, or go to ${c.shortUrl.removePrefix("https://")} and enter the code. Approve it while signed in to Nuvio."
            qr.setImageBitmap(qrBitmap(c.url.ifEmpty { c.shortUrl }, dp(240)))
            if (BuildConfig.DEBUG) android.util.Log.i("MarqueeNuvio", "code shown")
            while (System.currentTimeMillis() < c.expiresAt) {
                delay(c.every)
                when (Nuvio.pollTvLogin(c, nonce)) {
                    "approved" -> {
                        hint.text = "Signing in…"
                        try { Nuvio.finishTvLogin(c, nonce) } catch (e: Exception) {
                            hint.text = "Nuvio refused the sign-in (${e.message}). Here is a new code."
                            delay(3000); newCode(); return@launch
                        }
                        done(); return@launch
                    }
                    "expired", "consumed", "cancelled" -> break
                }
            }
            newCode() // codes run out: show a fresh one
        }
    }

    /** Typing instead: email and password in a stock dialog; a wrong one says so and the dialog stays */
    private fun askEmail() {
        val mail = EditText(this).apply { hint = "Email"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS; isSingleLine = true }
        val pass = EditText(this).apply { hint = "Password"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; isSingleLine = true }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val p = dp(24); setPadding(p, dp(8), p, 0); addView(mail); addView(pass) }
        val d = AlertDialog.Builder(this).setTitle("Sign in to Nuvio").setView(box)
            .setPositiveButton("Sign in", null).setNegativeButton("Cancel", null).create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (BuildConfig.DEBUG) android.util.Log.i("MarqueeNuvio", "email sign-in tried (email ${mail.text.length} chars, password ${pass.text.length})")
                if (mail.text.isBlank() || pass.text.isEmpty()) return@setOnClickListener
                lifecycleScope.launch {
                    try {
                        Nuvio.signIn(mail.text.toString(), pass.text.toString())
                        d.dismiss(); done()
                    } catch (e: Exception) {
                        if (BuildConfig.DEBUG) android.util.Log.i("MarqueeNuvio", "email sign-in refused")
                        Toast.makeText(this@NuvioLoginActivity, "Couldn't sign in: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            mail.requestFocus()
            if (BuildConfig.DEBUG) android.util.Log.i("MarqueeNuvio", "email dialog shown")
        }
        // Done on the password signs in, as the button does
        pass.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        pass.setOnEditorActionListener { _, _, _ -> d.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick(); true }
        d.show()
    }

    /** Signed in: Home opens for the account's profiles and add-ons */
    private fun done() {
        polling?.cancel()
        if (BuildConfig.DEBUG) android.util.Log.i("MarqueeNuvio", "signed in as ${Nuvio.email} profiles=${Nuvio.profiles.joinToString(",") { it.name }}")
        Toast.makeText(this, "Signed in as ${Nuvio.email.ifEmpty { "your Nuvio account" }}", Toast.LENGTH_LONG).show()
        Session.addons = emptyList()
        startActivity(Intent(this, HomeActivity::class.java).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun qrBitmap(text: String, size: Int): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
        val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
    }
}
