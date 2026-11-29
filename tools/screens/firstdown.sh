#!/usr/bin/env bash
# The first-Down check (Bikram, 2026-11-29): why the first Down on a freshly opened collection hesitates.
# Opens the Middle-earth collection, presses Down 0.5 s after its films show (cold), Up, then Down again (warm),
# while Perfetto records the system trace. Debug builds mark each key (its wait for the main thread, and the
# time until the next frame is drawn) and the app work on that path (mq.* sections). Under 2 minutes.
# Results: $OUT/trace.pftrace, $OUT/log.txt; tools/screens/firstdown.py turns them into $OUT/summary.md.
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
adb shell setprop persist.traced.enable 1
adb shell setprop debug.marquee.slow 0
adb shell setprop debug.marquee.omdb "'94%|92|8.9'"
# the app is already running (Home), as on the TV
adb shell am force-stop $P
adb shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 8
adb logcat -c
adb shell perfetto --background -o /data/misc/perfetto-traces/fd.pftrace -t 20s -b 64mb sched gfx view input am wm dalvik -a $P >/dev/null
sleep 1
adb shell am start -n $A --es id mq.middleearth --es type collections --es name "'The Lord of the Rings & The Hobbit'" >/dev/null
for _ in $(seq 1 100); do adb logcat -d -s Marquee | grep -q "films shown" && break; sleep 0.2; done
sleep 0.5
adb shell input keyevent 20   # cold Down
sleep 5
adb shell input keyevent 19   # Up
sleep 3
adb shell input keyevent 20   # warm Down
sleep 8                       # the trace ends 20 s after it started
adb pull /data/misc/perfetto-traces/fd.pftrace "$OUT/trace.pftrace" >/dev/null
adb logcat -d -s Marquee > "$OUT/log.txt"
adb shell setprop debug.marquee.omdb "''"
t1=$(date +%s)
echo "test_s=$((t1 - t0))" >> "$OUT/times.txt"
grep "key 20\|key 19\|films shown" "$OUT/log.txt"
