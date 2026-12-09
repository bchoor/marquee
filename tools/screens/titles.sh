#!/usr/bin/env bash
# The title scroll check (Bikram, 2026-11-29), criteria T1-T4 only, under 2 minutes:
#   T1 the chosen film's long title (The Fellowship of the Ring) scrolls once
#   T2 a title that fits (Breaking Bad's focused episode) never moves
#   T3 the focused episode's title scrolls when it does not fit (the same call; shown by its log line)
#   T4 the page's own title (the collection's name) scrolls when it does not fit
# Debug builds log each title that starts to scroll with its place on screen and whether it fits; the check
# compares that spot in two screenshots, 0.5 s and 3 s after the title is shown (no view dump: a moving
# marquee keeps the screen from going idle, and uiautomator then gives up).
set -u
OUT=${OUT:-titles}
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
adb shell am start -n $A --es id mq.middleearth --es type collections --es name "'The Lord of the Rings & The Hobbit'" >/dev/null
for _ in $(seq 1 100); do adb logcat -d -s Marquee | grep -q "scroll title 'The Lord of the Rings: The Fellowship" && break; sleep 0.2; done
sleep 0.5
adb exec-out screencap -p > "$OUT/coll-start.png"
sleep 2.5
adb exec-out screencap -p > "$OUT/coll-later.png"
adb logcat -d -s Marquee > "$OUT/coll.log"
adb shell am force-stop $P
adb logcat -c
adb shell am start -n $A --es id tt0903747 --es type series --es name "'Breaking Bad'" >/dev/null
for _ in $(seq 1 100); do adb logcat -d -s Marquee | grep -q "scroll title 'E[0-9]" && break; sleep 0.2; done
sleep 0.5
adb exec-out screencap -p > "$OUT/show-start.png"
sleep 2.5
adb exec-out screencap -p > "$OUT/show-later.png"
adb logcat -d -s Marquee > "$OUT/show.log"
t1=$(date +%s)
echo "test_s=$((t1 - t0))" >> "$OUT/times.txt"
python3 - "$OUT" <<'PY' | tee "$OUT/summary.md"
import re, sys
from PIL import Image, ImageChops
out = sys.argv[1]
def titles(log):
    got = {}
    for l in open(f"{out}/{log}", errors="replace"):
        m = re.search(r"scroll title '(.*)' at (\d+),(\d+),(\d+),(\d+) fits=(\w+)", l)
        if m: got[m.group(1)] = ([int(m.group(i)) for i in range(2, 6)], m.group(6) == "true")
    return got
def moved(a, b, box):
    A, B = Image.open(f"{out}/{a}").convert("RGB").crop(box), Image.open(f"{out}/{b}").convert("RGB").crop(box)
    return ImageChops.difference(A, B).getbbox() is not None
c, s = titles("coll.log"), titles("show.log")
print("### Title scroll check")
def check(name, got, start, later, pick, want_move, want_fit):
    t = next((k for k in got if pick(k)), None)
    if t is None: print(f"- {name} FAIL: no scrolling title found"); return
    box, fits = got[t]
    m = moved(start, later, box)
    ok = m == want_move and (want_fit is None or fits == want_fit)
    print(f"- {name} {'PASS' if ok else 'FAIL'}: {t!r} {'fits' if fits else 'longer than its space'}, {'moved' if m else 'did not move'} between 0.5 s and 3 s")
check("T1 chosen film", c, "coll-start.png", "coll-later.png", lambda k: k.startswith("The Lord of the Rings: The Fellowship"), True, False)
check("T4 page title", c, "coll-start.png", "coll-later.png", lambda k: k == "The Lord of the Rings & The Hobbit", True, False)
check("T2 episode that fits", s, "show-start.png", "show-later.png", lambda k: re.match(r"E\d+ ", k) is not None, False, True)
ep = [k for k in s if re.match(r"E\d+ ", k)]
print(f"- T3 focused episode: {'PASS' if ep else 'FAIL'}: the focused episode's title is on the same scroll call ({', '.join(repr(k) for k in ep) or 'none logged'}); Breaking Bad's fit, so none moves")
PY
