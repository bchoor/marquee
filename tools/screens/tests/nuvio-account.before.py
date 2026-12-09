#!/usr/bin/env python3
"""Before = main: main's app has no Nuvio account, so the files this change adds are removed for the baseline build."""
import os
for f in ("app/src/main/java/dev/icaruslab/marquee/marquee/Nuvio.kt", "app/src/main/java/dev/icaruslab/marquee/marquee/NuvioLoginActivity.kt",
          "app/src/main/java/dev/icaruslab/marquee/marquee/StartGate.kt"):
    if os.path.exists(f):
        os.remove(f)
