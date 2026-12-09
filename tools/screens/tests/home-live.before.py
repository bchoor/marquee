# The "before" build is main's app/ with only the test seed wired in (TestSeed.kt is new in this change and stays):
# the same Continue watching row, channels and splash as the "after" build, so only the change differs
d = "app/src/main/java/dev/icaruslab/marquee/marquee/"
def patch(f, a, b):
    s = open(d + f).read()
    assert a in s, (f, a)
    open(d + f, "w").write(s.replace(a, b, 1))
patch("Api.kt", "        if (preview) return emptyList()\n        val key = authKey ?: throw ApiError(\"signed out\")\n        val result = post(\"datastoreGet\"",
      "        if (preview) return TestSeed.library()\n        val key = authKey ?: throw ApiError(\"signed out\")\n        val result = post(\"datastoreGet\"")
patch("HomeActivity.kt", "(savedInstanceState == null && Api.authKey != null && !overLive)",
      "(savedInstanceState == null && (Api.authKey != null || BuildConfig.DEBUG && intent.hasExtra(\"testSplash\")) && !overLive)")
patch("HomeActivity.kt", "    private fun testHook(i: Intent) {\n", "    private fun testHook(i: Intent) {\n        TestSeed.apply(this, i)\n")
