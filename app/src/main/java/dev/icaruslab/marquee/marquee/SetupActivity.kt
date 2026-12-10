package dev.icaruslab.marquee.marquee

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/**
 * First run, nobody signed in (Bikram, 2026-12-10: "Stremio on one side, Nuvio on one side ... two icons ... just let
 * the person use it"): the two tiles and nothing else, Stremio first. Each opens its own sign-in; Back there comes here.
 */
class SetupActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        tiles.addView(tile("Stremio", 0xFF5B4BB5.toInt(), LoginActivity::class.java))
        tiles.addView(tile("Nuvio", 0xFF1E6E8C.toInt(), NuvioLoginActivity::class.java), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(96) })
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BG)
            addView(label("MARQUEE", 34f, Color.WHITE, bold = true).apply { letterSpacing = 0.25f })
            addView(tiles, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(56) })
        })
        val stremio = (tiles.getChildAt(0) as LinearLayout).getChildAt(0)
        stremio.post { stremio.requestFocus() }
    }

    /** One app: its letter on a coloured square, its name under it */
    private fun tile(name: String, color: Int, signIn: Class<*>) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val mark = label(name.take(1), 72f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER; focusCard(24, color) }
        addView(mark, LinearLayout.LayoutParams(dp(180), dp(180)))
        addView(label(name, 20f, Ui.TEXT, bold = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        mark.contentDescription = name
        // OK on the tile, or a touch anywhere on it (its name too)
        val open = android.view.View.OnClickListener { startActivity(Intent(this@SetupActivity, signIn)) }
        mark.setOnClickListener(open); setOnClickListener(open)
    }
}
