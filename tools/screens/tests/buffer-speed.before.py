# "Before" build for buffer-speed.sh: main's app (0.2.34 and what merged since). The Test workflow puts main's app/
# over this branch's, which leaves the two files this branch adds in place; they are taken out so main builds as it is.
import os
import sys
here = os.path.dirname(sys.argv[1])
for name in ("marquee/ScrubMaker.kt", "marquee/SourceReads.kt"):
    path = os.path.join(here, name)
    if os.path.exists(path):
        os.remove(path)
