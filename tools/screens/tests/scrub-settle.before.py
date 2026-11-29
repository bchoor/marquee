# "Before" build for scrub-settle.sh: main's PlayerControls.kt with only the test's log lines added
# (the head on each press, each seek, each new picture), so the same checks can run on the old behaviour.
import sys
p = sys.argv[1]
s = open(p).read()
for old, new in [
    ("                    scrubTo = target\n",
     "                    scrubTo = target\n                    android.util.Log.i(\"MarqueeScrub\", \"head $target\")\n"),
    ("                    scrubTo?.let { exo.seekTo(it) }\n",
     "                    scrubTo?.let { android.util.Log.i(\"MarqueeScrub\", \"seek $it\"); exo.seekTo(it) }\n"),
    ("        val picture = thumbs?.at(at)\n",
     "        val picture = thumbs?.at(at)\n        if (picture != null && picture !== lastPictureT) android.util.Log.i(\"MarqueeScrub\", \"picture at $at\")\n        lastPictureT = picture\n"),
    ("    private var scrubTo: Long? = null\n",
     "    private var scrubTo: Long? = null\n    private var lastPictureT: android.graphics.Bitmap? = null\n"),
]:
    assert s.count(old) == 1, old
    s = s.replace(old, new)
open(p, "w").write(s)
