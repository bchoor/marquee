#!/usr/bin/env bash
# Held Up/Down check (Bikram, 2026-11-29): why holding Up or Down on a collection's films or a show's episodes skips
# cards, and why Up jumps to the top of the page. A real hold: the emulator gets one key-down, the input
# dispatcher repeats it as a remote does, then the key-up. Debug builds log every key (what had the remote, which path
# the frame took) and every focus change under the tag MarqueeHeld. Under 2 minutes. Results: $OUT/held-*.txt, $OUT/summary.md.
set -u
OUT=${OUT:-held}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=com.bchoor.marquee
A=$P/com.notdxbi.dxbi.tv.marquee.TitleActivity
mkdir -p "$OUT"
t0=$(date +%s)
adb install -r "$APK" >/dev/null
adb root >/dev/null 2>&1; adb wait-for-device; sleep 2
adb shell id | head -1
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell setprop debug.marquee.slow 0
adb shell setprop debug.marquee.omdb "'94%|92|8.9'"
adb shell am force-stop $P
adb shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 8
# the input device that has the arrow keys
DEV=$(adb shell getevent -p | awk '/^add device/ {d=$4} /KEY.*\(0067\)|0067/ && d != "" {print d; exit}')
[ -z "$DEV" ] && DEV=$(adb shell getevent -p | awk '/^add device/ {d=$4} /0067/ {print d; exit}')
echo "input device: $DEV" | tee "$OUT/summary.md"
# KEY_UP 103, KEY_DOWN 108
# the arrows pressed back to back, in one process (as fast as the input service takes them), then one at a time
rapid() { adb shell "input keyevent $(printf "$1 %.0s" $(seq 1 12))"; }
slow() { for _ in $(seq 1 12); do adb shell input keyevent $1; done; }
run() { # name start-args
  local n=$1; shift
  adb logcat -c
  adb shell am start -n $A "$@" >/dev/null
  if [ "$n" = coll ]; then
    for _ in $(seq 1 100); do adb logcat -d -s Marquee | grep -q "films shown" && break; sleep 0.2; done
    sleep 1
  else sleep 7; fi
  adb exec-out screencap -p > "$OUT/$n-0-start.png"
  rapid 20; sleep 1; adb exec-out screencap -p > "$OUT/$n-1b.png"; slow 20
  sleep 1
  adb exec-out screencap -p > "$OUT/$n-1-after-down.png"
  rapid 19; sleep 1; slow 19
  sleep 1
  adb exec-out screencap -p > "$OUT/$n-2-after-up.png"
  adb logcat -d -s MarqueeHeld > "$OUT/held-$n.txt"
}
run coll --es id mq.middleearth --es type collections --es name "'The Lord of the Rings & The Hobbit'"
run show --es id tt0903747 --es type series --es name "'Breaking Bad'"
adb shell setprop debug.marquee.omdb "''"
t1=$(date +%s)
echo "test_s=$((t1 - t0))" >> "$OUT/times.txt"
for n in coll show; do
  { echo; echo "### $n: every key and focus move"; cat "$OUT/held-$n.txt" | sed 's/.*MarqueeHeld: //'; } >> "$OUT/summary.md"
done
cat "$OUT/summary.md"
