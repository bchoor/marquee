package dev.icaruslab.marquee.marquee

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * The start of the app, as Nuvio has it: "Who's watching?"
 * with round avatars, a PIN screen for a locked profile, then MARQUEE and a spinner on the profile's colour
 * until Home's first row is in. Home loads hidden behind it the whole time.
 */
class StartGate(private val activity: AppCompatActivity) {
    val view = FrameLayout(activity).apply { isClickable = true }
    private val loading = LinearLayout(activity)
    private val behind = ArrayList<View>()
    private var picker: View? = null
    private var pin: View? = null
    /** The avatar the PIN screen was opened from: the remote goes back to it */
    private var pinFrom: View? = null
    private var ready = false
    private var holding = false
    private var gone = false
    private val t0 = android.os.SystemClock.uptimeMillis()
    private var shownColor = BASE

    var onRevealed: () -> Unit = {}

    init {
        paint(BASE, false)
        loading.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(wordmark(48))
            addView(ProgressBar(activity).apply { isIndeterminate = true; indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) },
                LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)).apply { topMargin = activity.dp(32) })
        }
        view.addView(loading, match())
    }

    fun elapsed() = android.os.SystemClock.uptimeMillis() - t0

    /** The loading screen shows; never stuck on it */
    fun start() { Handler(Looper.getMainLooper()).postDelayed({ done() }, 10_000) }

    /** Home's first row is in: the gate goes, unless a profile is still to be picked */
    fun done() {
        ready = true
        if (!holding) leave()
    }

    /** Home reloads for another profile: the gate waits for its rows again */
    fun reloading() { ready = false }

    /** Home is not drawn while the gate covers it (laid out and loading, never drawn) */
    fun hideBehind() {
        val parent = view.parent as? ViewGroup ?: return
        for (i in 0 until parent.childCount) parent.getChildAt(i).takeIf { it !== view && it.visibility == View.VISIBLE }?.let { it.visibility = View.INVISIBLE; behind += it }
    }

    private fun leave() {
        if (gone || view.parent == null) return
        gone = true
        if (LogFile.debugLogging) Timber.tag("MarqueeSplash").d("reveal t=${elapsed()}")
        behind.forEach { it.visibility = View.VISIBLE }
        behind.clear()
        onRevealed()
        view.animate().alpha(0f).setDuration(200).withEndAction { (view.parent as? ViewGroup)?.removeView(view) }.start()
    }

    // ---- Who's watching? ----
    val pickerShown get() = picker != null && pin == null
    val pinShown get() = pin != null
    /** The profile whose avatar has the remote on Who's watching?, if any */
    fun focusedProfile(): String? = activity.currentFocus?.takeIf { f -> picker?.let { p -> generateSequence(f.parent) { it.parent }.any { it === p } } == true }?.tag as? String

    /** Still up (not yet leaving) */
    val open get() = !gone

    /**
     * "Who's watching?": one avatar per profile in [names] ("" the main one), the remote on [current].
     * OK on one calls [pick] (after its PIN, for a locked Nuvio profile). Profiles are managed on their account, never here.
     */
    fun showPicker(names: List<String>, current: String, pick: (String) -> Unit, manage: () -> Unit): List<String> {
        holding = true
        Trakt.refreshAvatars(names)
        picker?.let { view.removeView(it) }
        loading.visibility = View.GONE
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(48), activity.dp(40), activity.dp(48), activity.dp(32))
        }
        page.addView(wordmark(44))
        page.addView(activity.label("Who's watching?", 44f, bold = true).apply { gravity = Gravity.CENTER; letterSpacing = -0.01f },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(28) })
        page.addView(activity.label("Select a profile to continue", 18f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(12) })
        page.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; clipChildren = false }
        var start: View? = null
        for (n in names) {
            val card = card(n, pick)
            row.addView(card, LinearLayout.LayoutParams(activity.dp(152), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = activity.dp(14); marginEnd = activity.dp(14) })
            if (n == current) start = card
        }
        page.addView(row)
        // the one place to add profiles and accounts
        page.addView(activity.pillButton(null, "Manage profiles").apply { isFocusable = true; setOnClickListener { manage() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.dp(32) })
        page.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))
        view.addView(page, match())
        picker = page
        val first = start ?: row.getChildAt(0)
        first?.post { first.requestFocus() }
        if (LogFile.debugLogging) Timber.tag("MarqueeProfile").d("cards t=${elapsed()} names=${names.joinToString(",") { Extensions.profileLabel(it) + "/" + Extensions.accountLabel(it) }}")
        return names.map { Extensions.profileLabel(it) }
    }

    /** One profile: a round avatar (its picture, else its letter on its colour), the ring when focused, ★ and PRIMARY on the main one */
    private fun card(name: String, pick: (String) -> Unit): View {
        val ctx = activity
        val primary = name.isEmpty()
        val color = colorOf(name)
        val label = Extensions.profileLabel(name)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(10), ctx.dp(8))
            isFocusable = true
            isFocusableInTouchMode = true
            clipChildren = false
            contentDescription = label
            tag = name
        }
        val holder = FrameLayout(ctx).apply { clipChildren = false }
        val ring = View(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(ctx.dp(1), Ui.GATE_RING) } }
        holder.addView(ring, FrameLayout.LayoutParams(ctx.dp(110), ctx.dp(110), Gravity.CENTER))
        val face = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) = o.setOval(0, 0, v.width, v.height)
            }
        }
        val letter = ctx.label(label.take(1).uppercase(), 40f, bold = true).apply { gravity = Gravity.CENTER }
        holder.addView(letter, FrameLayout.LayoutParams(ctx.dp(98), ctx.dp(98), Gravity.CENTER))
        holder.addView(face, FrameLayout.LayoutParams(ctx.dp(98), ctx.dp(98), Gravity.CENTER))
        face.background.alpha = 0
        letter.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        ProfileUi.avatar(ctx, name, ctx.dp(104), { true }) { d -> if (d !is LetterIcon) { face.setImageDrawable(d); letter.visibility = View.INVISIBLE } }
        if (primary) {
            val star = ctx.label("★", 14f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = LayerDrawable(arrayOf(
                    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BASE) },
                    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GOLD) })).apply { setLayerInset(1, ctx.dp(2), ctx.dp(2), ctx.dp(2), ctx.dp(2)) }
            }
            holder.addView(star, FrameLayout.LayoutParams(ctx.dp(26), ctx.dp(26), Gravity.BOTTOM or Gravity.END).apply { marginEnd = ctx.dp(12); bottomMargin = ctx.dp(12) })
        }
        box.addView(holder, LinearLayout.LayoutParams(ctx.dp(126), ctx.dp(126)))
        val nameView = ctx.label(label, 17f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        box.addView(nameView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(12) })
        // both accounts signed in: each card says which account its profile and add-ons come from
        if (Nuvio.signedIn && Api.authKey != null) box.addView(ctx.label(Extensions.accountLabel(name), 13f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(2) })
        box.addView(ctx.label(if (primary) "PRIMARY" else "", 11f, GOLD, bold = true).apply { gravity = Gravity.CENTER; letterSpacing = 0.07f },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(20)).apply { topMargin = ctx.dp(8) })
        box.setOnFocusChangeListener { _, has ->
            box.animate().scaleX(if (has) 1.04f else 1f).scaleY(if (has) 1.04f else 1f).setDuration(160).withEndAction {
                // debug: what the focus shows once it has grown, for tools/screens/tests/nuvio-account.sh (D2)
                if (has && box.isFocused && LogFile.debugLogging) Timber.tag("MarqueeProfile").d("focus $label scale=${box.scaleX} ring=${ring.scaleX > 1f} tint=${hex(shownColor)}")
            }.start()
            (ring.background as GradientDrawable).setStroke(ctx.dp(if (has) 3 else 1), if (has) Color.WHITE else Ui.GATE_RING)
            // the avatar grows from 98 to 104 dp inside its ring, as Nuvio's does
            val grow = if (has) 104f / 98f else 1f
            for (v in listOf(face, letter, ring)) v.animate().scaleX(grow).scaleY(grow).setDuration(160).start()
            nameView.setTextColor(if (has) Ui.TEXT else Ui.MUTED)
            nameView.setTypeface(null, if (has) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            if (has) paint(color, true)
        }
        box.setOnClickListener { if (Nuvio.locked(name)) { pinFrom = box; askPin(name, pick) } else pick(name) }
        // holding OK does nothing (profiles are managed on their account), and never counts as OK:
        // once OK repeats, its release is swallowed instead of clicking
        var held = false
        box.setOnLongClickListener { true }
        box.setOnKeyListener { _, code, e ->
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
            when {
                e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 -> { held = false; false }
                e.action == KeyEvent.ACTION_DOWN -> { held = true; true }
                e.action == KeyEvent.ACTION_UP && held -> { held = false; true }
                else -> false
            }
        }
        return box
    }

    // ---- PIN ----
    /** Nuvio's PIN screen: four boxes filled from the remote's digits, checked by Nuvio at the fourth */
    private fun askPin(name: String, pick: (String) -> Unit) {
        val ctx = activity
        val label = Extensions.profileLabel(name)
        val page = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
        }
        page.addView(ctx.label("Enter your PIN to access $label.", 42f, bold = true).apply { gravity = Gravity.CENTER })
        val boxes = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val cells = (0 until 4).map {
            ctx.label("", 40f, bold = true).apply { gravity = Gravity.CENTER }.also { c ->
                boxes.addView(c, LinearLayout.LayoutParams(ctx.dp(118), ctx.dp(118)).apply { marginStart = ctx.dp(7); marginEnd = ctx.dp(7) })
            }
        }
        page.addView(boxes, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(36) })
        val support = ctx.label(SUPPORT, 18f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        page.addView(support, LinearLayout.LayoutParams(ctx.dp(720), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(28) })
        page.addView(ctx.label("Forgot PIN? Reset it from your Nuvio account on nuvio website.", 14f, Ui.MUTED, lines = 2).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(ctx.dp(720), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(10) })
        page.addView(ctx.label("Press back to cancel", 14f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(28) })
        var typed = ""
        var error = false
        var working = false
        fun draw() {
            cells.forEachIndexed { i, c ->
                c.text = if (i < typed.length) "•" else ""
                val active = i == typed.length && !working
                c.background = GradientDrawable().apply {
                    cornerRadius = ctx.dp(8).toFloat()
                    setColor(if (error) Ui.GATE_PIN_ERROR_BG else Ui.GATE_PIN_BOX)
                    setStroke(ctx.dp(if (active) 3 else 1), when { error -> Ui.GATE_PIN_ERROR; active -> Color.WHITE; else -> Ui.GATE_PIN_EDGE })
                }
            }
        }
        draw()
        page.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN || working) return@setOnKeyListener code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || code == KeyEvent.KEYCODE_DEL
            val digit = when (code) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> code - KeyEvent.KEYCODE_0
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> code - KeyEvent.KEYCODE_NUMPAD_0
                else -> -1
            }
            if (code == KeyEvent.KEYCODE_DEL) { typed = typed.dropLast(1); draw(); return@setOnKeyListener true }
            if (digit < 0 || typed.length >= 4) return@setOnKeyListener false
            typed += digit
            if (error) { error = false; support.text = SUPPORT; support.setTextColor(Ui.MUTED) }
            draw()
            if (typed.length == 4) {
                working = true
                support.text = "Verifying…"
                draw()
                activity.lifecycleScope.launch {
                    val wrong = try { Nuvio.checkPin(name, typed) } catch (e: Exception) { "Couldn't check the PIN (${e.message})" }
                    if (LogFile.debugLogging) Timber.tag("MarqueeProfile").d("pin $label: ${wrong ?: "ok"}")
                    working = false
                    typed = ""
                    if (wrong == null) { closePin(); pick(name) }
                    else {
                        error = true
                        support.text = if (wrong == "Wrong PIN") "Current PIN is incorrect." else wrong
                        support.setTextColor(Ui.GATE_PIN_ERROR_TEXT)
                        draw()
                    }
                }
            }
            true
        }
        picker?.visibility = View.GONE
        view.addView(page, match())
        pin = page
        page.post { page.requestFocus() }
        if (LogFile.debugLogging) Timber.tag("MarqueeProfile").d("pin screen $label")
    }

    /** Back on the PIN screen: the avatars again, the remote on the one it came from */
    fun closePin() {
        val p = pin ?: return
        pin = null
        view.removeView(p)
        picker?.visibility = View.VISIBLE
        val back = pinFrom ?: (picker as? ViewGroup)?.findViewWithTag<View>(Extensions.profile)
        back?.post { back.requestFocus() }
    }

    /** A profile was picked: the avatars go and the loading screen shows in its colour until Home is in */
    fun release(name: String) {
        closePin()
        picker?.let { view.removeView(it) }
        picker = null
        paint(colorOf(name), true)
        loading.visibility = View.VISIBLE
        // debug: what the loading screen shows, for tools/screens/tests/nuvio-account.sh (D4)
        if (LogFile.debugLogging) Timber.tag("MarqueeProfile").d("loading ${Extensions.profileLabel(name)} tint=${hex(colorOf(name))} shown=${loading.isShown}" +
            " word=${(loading.getChildAt(0) as? TextView)?.text} spinner=${loading.getChildAt(1) is ProgressBar && loading.getChildAt(1).isShown} t=${elapsed()}")
        holding = false
        if (ready) leave()
    }

    // ---- Look ----
    private fun wordmark(heightDp: Int): TextView = activity.label("MARQUEE", heightDp * 0.72f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        letterSpacing = 0.3f
    }

    /** Nuvio's background: the profile's colour fading down to near black, and from the left */
    private fun paint(color: Int, animate: Boolean) {
        val from = shownColor
        shownColor = color
        fun set(c: Int) {
            view.background = LayerDrawable(arrayOf(
                GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(mix(ELEVATED, c, 0.3f), mix(BASE, c, 0.14f), BASE)),
                GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(alpha(c, 0.26f), alpha(c, 0.08f), Color.TRANSPARENT, Color.TRANSPARENT))))
        }
        if (!animate || from == color) { set(color); return }
        ValueAnimator.ofFloat(0f, 1f).apply { duration = 240; addUpdateListener { set(mix(from, color, it.animatedValue as Float)) } }.start()
    }

    companion object {
        private const val BASE = Ui.GATE_BASE
        private const val ELEVATED = Ui.GATE_ELEVATED
        private const val GOLD = Ui.GATE_GOLD
        private const val SUPPORT = "Use your remote or keyboard to enter 4 digits."
        private val PALETTE = Ui.GATE_PALETTE

        /** A profile's colour: its Nuvio colour, else one of Nuvio's by its place */
        fun colorOf(name: String): Int {
            Nuvio.profile(name)?.color?.takeIf { it.startsWith("#") }?.let { c -> try { return Color.parseColor(c) } catch (_: Exception) { } }
            val i = (listOf("") + Extensions.profiles).indexOf(name).coerceAtLeast(0)
            return PALETTE[i % PALETTE.size]
        }

        private fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())

        private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

        private fun alpha(c: Int, a: Float) = Color.argb((a * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))
    }
}
