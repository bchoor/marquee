"""The before build (main) gets the same debug log lines as the change, so C1 can measure it: MainWatch over the
player, "exit start" as finishWith begins, "home drawn" on Home's next frame. Nothing else of main changes."""
import sys
base = "app/src/main/java/dev/icaruslab/marquee/"
def edit(p, a, b):
    s = open(base + p).read()
    assert s.count(a) == 1, (p, a)
    open(base + p, "w").write(s.replace(a, b))
edit("PlayerActivity.kt", "        super.onCreate(savedInstanceState)\n        // Phones play",
     "        super.onCreate(savedInstanceState)\n        if (BuildConfig.DEBUG) dev.icaruslab.marquee.marquee.MainWatch.watch(600_000)\n        // Phones play")
edit("PlayerActivity.kt", "        if (closed) return\n        closed = true\n        maker?.stop()",
     "        if (closed) return\n        closed = true\n        if (BuildConfig.DEBUG) android.util.Log.i(\"MarqueeExit\", \"exit start at ${android.os.SystemClock.uptimeMillis()}\")\n        maker?.stop()")
edit("marquee/HomeActivity.kt", "    override fun onResume() {\n        super.onResume()\n",
     "    override fun onResume() {\n        super.onResume()\n        if (BuildConfig.DEBUG) android.view.Choreographer.getInstance().postFrameCallback { android.util.Log.i(\"MarqueeExit\", \"home drawn at ${android.os.SystemClock.uptimeMillis()}\") }\n")
