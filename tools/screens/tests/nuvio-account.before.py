#!/usr/bin/env python3
"""Before = main: main's app has no Nuvio account, so the files this change adds are removed for the baseline build."""
import os
for f in ("app/src/main/java/com/notdxbi/dxbi/tv/marquee/Nuvio.kt", "app/src/main/java/com/notdxbi/dxbi/tv/marquee/NuvioLoginActivity.kt",
          "app/src/main/java/com/notdxbi/dxbi/tv/marquee/StartGate.kt"):
    if os.path.exists(f):
        os.remove(f)
