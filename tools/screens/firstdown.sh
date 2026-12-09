#!/usr/bin/env bash
# The first-Down check (Bikram, 2026-11-29): why the first Down on a freshly opened collection hesitates.
# Opens the Middle-earth collection, presses Down 0.5 s after its films show (cold), Up, then Down again (warm).
# Debug builds log each key (its wait for the main thread, and when the next frame is drawn) and, for the page's
# first 15 s, every main-thread message over 16 ms with what it was and the app work inside it. Under 2 minutes.
# Results: $OUT/log.txt, $OUT/summary.md.
set -u
OUT=${OUT:-firstdown}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=dev.icaruslab.marquee
A=$P/dev.icaruslab.marquee.marquee.TitleActivity
mkdir -p "$OUT"
t0=$(date +%s)
adb install -r "$APK" >/dev/null
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell setprop debug.marquee.slow 0
adb shell setprop debug.marquee.omdb "'94%|92|8.9'"
# the app is already running (Home), as on the TV
adb shell am force-stop $P
adb shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 8
adb logcat -c
adb shell am start -n $A --es id mq.middleearth --es type collections --es name "'The Lord of the Rings & The Hobbit'" >/dev/null
for _ in $(seq 1 100); do adb logcat -d -s Marquee | grep -q "films shown" && break; sleep 0.2; done
sleep 0.5
adb shell input keyevent 20   # cold Down
sleep 5
adb shell input keyevent 19   # Up
sleep 3
adb shell input keyevent 20   # warm Down
sleep 1
adb logcat -d -s Marquee > "$OUT/log.txt"
# T1: back on The Fellowship of the Ring, its title 0.5 s and 3 s after landing
adb shell input keyevent 19
sleep 0.5
adb exec-out screencap -p > "$OUT/t1-start.png"
sleep 2
adb exec-out screencap -p > "$OUT/t1-later.png"
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$OUT/coll.xml"
# the show page: the focused episode's title (they fit: it must not move)
adb shell am start -n $A --es id tt0903747 --es type series --es name "'Breaking Bad'" >/dev/null
sleep 6
adb exec-out screencap -p > "$OUT/t3-start.png"
sleep 2.5
adb exec-out screencap -p > "$OUT/t3-later.png"
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$OUT/show.xml"
adb shell setprop debug.marquee.omdb "''"
t1=$(date +%s)
echo "test_s=$((t1 - t0))" >> "$OUT/times.txt"
grep -o "I Marquee : key.*\|I Marquee : films.*" "$OUT/log.txt" | tee "$OUT/summary.md"
# T1/T2: a title's pixels 0.5 s and 3 s after landing: a long one has moved, one that fits has not
python3 - "$OUT" <<'PY2' | tee -a "$OUT/summary.md"
import re, sys, xml.etree.ElementTree as ET
from PIL import Image, ImageChops
out = sys.argv[1]
def node(xml, test):
    try: root = ET.parse(f"{out}/{xml}").getroot()
    except Exception: return None
    return next((n for n in root.iter("node") if test(n.get("text") or "")), None)
def moved(a, b, n):
    x1, y1, x2, y2 = [int(v) for v in re.findall(r"\d+", n.get("bounds"))]
    A, B = Image.open(f"{out}/{a}").crop((x1, y1, x2, y2)), Image.open(f"{out}/{b}").crop((x1, y1, x2, y2))
    return ImageChops.difference(A.convert("RGB"), B.convert("RGB")).getbbox() is not None
for c, xml, a, b, test, want in [
    ("T1", "coll.xml", "t1-start.png", "t1-later.png", lambda t: t.startswith("The Lord of the Rings: The Fellowship"), True),
    ("T4 (the page's own title, longer than its space)", "coll.xml", "t1-start.png", "t1-later.png", lambda t: t == "The Lord of the Rings & The Hobbit", True),
    ("T2 (an episode title that fits)", "show.xml", "t3-start.png", "t3-later.png", lambda t: t.startswith("E") and re.match(r"E\d+ ", t) is not None or t == "Pilot", False)]:
    n = node(xml, test)
    if n is None: print(f"- {c} FAIL: title not found"); continue
    m = moved(a, b, n)
    print(f"- {c} {'PASS' if m == want else 'FAIL'}: {n.get('text')!r} {'moved' if m else 'did not move'} between 0.5 s and 3 s")
PY2
