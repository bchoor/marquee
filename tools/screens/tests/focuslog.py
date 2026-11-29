# Adds the debug-only focus/key log (tag MarqueeFocus) to PlayerActivity.kt, for open-arrows.sh.
# Used on the before build; the app itself carries the same lines (they print only in debuggable builds).
import os, sys
p = os.path.join(os.path.dirname(sys.argv[1]), "PlayerActivity.kt")
s = open(p).read()
if "MarqueeFocus" in s:
    sys.exit(0)
a = "        upNextCard = findViewById(R.id.up_next)\n"
b = a + """        // debug builds: every focus change in the player, for the emulator tests (tools/screens/tests)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, v -> android.util.Log.i("MarqueeFocus", "focus " + focusName(v)) }
"""
c = "    override fun dispatchKeyEvent(event: KeyEvent): Boolean {\n"
d = c + """        if (event.action == KeyEvent.ACTION_DOWN && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            android.util.Log.i("MarqueeFocus", "key ${event.keyCode} on " + focusName(currentFocus) + (if (::controls.isInitialized) " controls=${controls.visible} panel=${controls.panelOpen}" else ""))
"""
e = "    private fun segmentEnd("
f = """    private fun focusName(v: View?): String =
        if (v == null) "none" else if (v.id != View.NO_ID) try { resources.getResourceEntryName(v.id) } catch (_: Exception) { v.javaClass.simpleName } else v.javaClass.simpleName

""" + e
for x, y in [(a, b), (c, d), (e, f)]:
    assert s.count(x) == 1, x
    s = s.replace(x, y)
open(p, "w").write(s)
