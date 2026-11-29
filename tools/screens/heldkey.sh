#!/usr/bin/env bash
# Held Up/Down check (Bikram, 2026-11-29). A debug-only broadcast holds a key with real repeat counts (repeatCount 1..n).
# Collections: from film 1, hold Down 5 repeats -> the focus must be film 6's Play, never null on arrival.
# Episodes: from mid-list hold Up past E1 -> stays on E1; then one fresh Up leaves it. Under 2 minutes.
set -u
OUT=${OUT:-heldkey}; APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=com.bchoor.marquee; A=$P/com.notdxbi.dxbi.tv.marquee.TitleActivity
mkdir -p "$OUT"; t0=$(date +%s)
adb install -r "$APK" >/dev/null
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell setprop debug.marquee.legacyhold "${LEGACY:-0}"
adb shell setprop debug.marquee.omdb "'94%|92|8.9'"
adb shell am force-stop $P
adb shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1; sleep 8
hold() { adb shell am broadcast -a com.bchoor.marquee.HOLD --es key "$1" --ei n "$2" --ei ms 60 >/dev/null; sleep $(( ($2 + 1) * 60 / 1000 + 2 )); }
focus() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | tr '>' '\n' | grep 'focused="true"' | grep -oE '(text|content-desc)="[^"]*"' | head -3 | tr '\n' ' '; echo; }
adb logcat -c
adb shell am start -n $A --es id mq.middleearth --es type collections --es name "'The Lord of the Rings & The Hobbit'" >/dev/null
for _ in $(seq 1 100); do adb logcat -d -s Marquee | grep -q "films shown" && break; sleep 0.2; done
sleep 1
echo "coll start: $(focus)" | tee "$OUT/summary.md"
hold DOWN 5
echo "coll after 1 press + 5 repeats Down (expect film 7: one press + 5 repeats): $(focus)" | tee -a "$OUT/summary.md"
adb logcat -d -s MarqueeHold AndroidRuntime:E | sed 's/.*MarqueeHold: //' | tee -a "$OUT/summary.md"
adb logcat -c
adb shell am start -n $A --es id tt0903747 --es type series --es name "'Breaking Bad'" >/dev/null
sleep 7
hold DOWN 2
echo "show mid-list: $(focus)" | tee -a "$OUT/summary.md"
adb logcat -c
hold UP 12
echo "show after 1 press + 12 repeats Up (expect first episode): $(focus)" | tee -a "$OUT/summary.md"
adb logcat -d -s MarqueeHold AndroidRuntime:E | sed 's/.*MarqueeHold: //' >> "$OUT/summary.md"
adb shell input keyevent 19; sleep 1
echo "show after one fresh Up (expect Season pills): $(focus)" | tee -a "$OUT/summary.md"
adb shell setprop debug.marquee.omdb "''"
echo "test_s=$(( $(date +%s) - t0 ))" >> "$OUT/times.txt"
# (run after the fix: held Up/Down stops at a zone edge, a held key is not lost while a card hands over the remote)
