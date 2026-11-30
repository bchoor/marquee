# Adds the testShowType seed knob to TestSeed.kt on the before build (main), so cw-show.sh seeds the same entry there.
import os, sys
p = os.path.join(os.path.dirname(sys.argv[1]), "marquee", "TestSeed.kt")
s = open(p).read()
if "testShowType" in s:
    sys.exit(0)
a = 'entry("tt0903747", "series", "Breaking Bad"'
assert s.count(a) == 1, a
s = s.replace(a, 'entry("tt0903747", i.getStringExtra("testShowType") ?: "series", "Breaking Bad"')
open(p, "w").write(s)
