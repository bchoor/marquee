# The "before" build is main's app/: it gets the same debug DEAD broadcast in Frame.kt, so only the fix differs
import sys
p="app/src/main/java/com/notdxbi/dxbi/tv/marquee/Frame.kt"
s=open(p).read()
old='''    override fun onStart() { super.onStart(); if (com.notdxbi.dxbi.tv.BuildConfig.DEBUG) registerHold() }'''
new='''    override fun onStart() { super.onStart(); if (com.notdxbi.dxbi.tv.BuildConfig.DEBUG) { registerHold(); registerDead() } }

    /**
     * Debug builds only: `am broadcast -a com.bchoor.marquee.DEAD --es key <source key>` marks that source DOWN the way
     * the player does, while this page waits stopped behind it (tools/screens/tests/down-sync.sh). Kept until the page goes.
     */
    private var deadReceiver: android.content.BroadcastReceiver? = null
    private fun registerDead() {
        if (deadReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) { i.getStringExtra("key")?.let { DeadSources.mark(it) } }
        }
        deadReceiver = r
        val f = android.content.IntentFilter("com.bchoor.marquee.DEAD")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, android.content.Context.RECEIVER_EXPORTED) else registerReceiver(r, f)
    }
    override fun onDestroy() { deadReceiver?.let { unregisterReceiver(it) }; deadReceiver = null; super.onDestroy() }'''
assert old in s, p
open(p,'w').write(s.replace(old,new))
