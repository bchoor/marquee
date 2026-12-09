# The "before" build is main's app/ with only the test hook "testSlowMs" added (the library answers later),
# so both builds show the same loading moment and only the change differs
d = "app/src/main/java/dev/icaruslab/marquee/marquee/"
def patch(f, a, b):
    s = open(d + f).read()
    assert a in s, (f, a)
    open(d + f, "w").write(s.replace(a, b, 1))
patch("Api.kt", "        if (preview) return TestSeed.library()", "        if (preview) { TestSeed.slow(); return TestSeed.library() }")
patch("TestSeed.kt", "    fun apply(ctx: Context, i: Intent) {\n",
      "    suspend fun slow() { Prefs.text(\"test_slow\").toLongOrNull()?.takeIf { it > 0 }?.let { kotlinx.coroutines.delay(it) } }\n\n"
      "    fun apply(ctx: Context, i: Intent) {\n        if (i.hasExtra(\"testSlowMs\")) Prefs.setText(\"test_slow\", i.getIntExtra(\"testSlowMs\", 0).toString())\n")
