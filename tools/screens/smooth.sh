#!/usr/bin/env bash
# The Smooth lists check (AGENTS.md, the maintainer 2026-11-29): the main thread only draws.
# Opens Home, a show (Breaking Bad) and a collection (Middle-earth) with no key presses. Debug builds log, for each
# page's first 15 s, every main-thread message over 16 ms with the app work inside it (MainWatch). It fails when one
# of them holds a redraw of a card that changed nothing (mq.bind.same, C1) or an add-on, TMDB or collection answer
# being turned into cards (mq.parse, C2). Under 2 minutes. Results: $OUT/log.txt, $OUT/summary.md.
set -u -o pipefail
OUT=${OUT:-smooth}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=dev.icaruslab.marquee
A=$P/dev.icaruslab.marquee.marquee.TitleActivity
mkdir -p "$OUT"
t0=$(date +%s)
adb install -r "$APK" >/dev/null
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell am force-stop $P
adb logcat -c
adb shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 15
adb shell am start -n $A --es id tt0903747 --es type series --es name "'Breaking Bad'" >/dev/null
sleep 12
adb shell am start -n $A --es id mq.middleearth --es type collections --es name "'The Lord of the Rings & The Hobbit'" >/dev/null
sleep 12
adb logcat -d -s Marquee > "$OUT/log.txt"
echo "test_s=$(( $(date +%s) - t0 ))" >> "$OUT/times.txt"
python3 - "$OUT/log.txt" <<'PY' | tee "$OUT/summary.md"
import re, sys
busy = [l.split("I Marquee", 1)[-1].strip() for l in open(sys.argv[1], errors="replace") if "main busy" in l]
print(f"main-thread messages over 16 ms: {len(busy)}")
fails = 0
for c, tag, what in [("C1", "mq.bind.same ", "a redraw of an unchanged card"), ("C2", "mq.parse ", "an answer turned into cards")]:
    hit = [l for l in busy if tag in l]
    print(f"- {c} {'PASS' if not hit else 'FAIL'}: {len(hit)} of them hold {what}")
    for l in hit[:8]: print(f"    {l[:300]}")
    fails += bool(hit)
sys.exit(1 if fails else 0)
PY
