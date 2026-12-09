# The "before" build is main's app/ with only the test seed wired in: the same two My List films as the
# "after" build (TestSeed's testWatchlist is new in this change), so only the change differs
d = "app/src/main/java/dev/icaruslab/marquee/marquee/"
s = open(d + "TestSeed.kt").read()
a = '        // "testLive": a base URL'
assert a in s
seed = '''        if (i.hasExtra("testWatchlist")) Prefs.setText("test_library", JSONArray()
            .put(JSONObject().put("_id", "tt30144839").put("type", "movie").put("name", "Film In Cinemas").put("poster", "").put("removed", false).put("temp", false).put("_mtime", "2026-11-30T10:00:00.000Z"))
            .put(JSONObject().put("_id", "tt26581740").put("type", "movie").put("name", "Film Streaming").put("poster", "").put("removed", false).put("temp", false).put("_mtime", "2026-11-29T10:00:00.000Z"))
            .toString())
'''
open(d + "TestSeed.kt", "w").write(s.replace(a, seed + a, 1))
