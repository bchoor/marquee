#!/usr/bin/env bash
# The first-Down check (Bikram, 2026-11-29): why the first Down on a freshly opened collection hesitates.
# Opens the Middle-earth collection, presses Down 0.5 s after its films show (cold), Up, then Down again (warm).
# Debug builds log each key (its wait for the main thread, and when the next frame is drawn) and, for the page's
# first 15 s, every main-thread message over 16 ms with what it was and the app work inside it. Under 2 minutes.
# Results: $OUT/log.txt, $OUT/summary.md.
set -u
OUT=${OUT:-firstdown}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=com.bchoor.marquee
A=$P/com.notdxbi.dxbi.tv.marquee.TitleActivity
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
adb shell setprop debug.marquee.omdb "''"
t1=$(date +%s)
echo "test_s=$((t1 - t0))" >> "$OUT/times.txt"
grep -o "I Marquee.*" "$OUT/log.txt" | tee "$OUT/summary.md"
