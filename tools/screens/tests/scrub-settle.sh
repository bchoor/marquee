#!/usr/bin/env bash
# Scrub settle (PR: stop scrubbing from reloading the video). Three checks, read from the app log:
#   1. Right x5 quickly: no seek during the presses, then exactly one, 25 s on, after the remote settles
#   2. Right x3 then OK: exactly one seek, at once (well before the 1 s settle)
#   3. The scrub picture changes between press 1 and press 3, with no seek yet
# Uses a 2 min test film served the Jellyfin way (stream, item Trickplay field, one tile). Prints PASS/FAIL per check.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
WORK=$(mktemp -d)
mkdir -p "$WORK/jf/Videos/scrubtest/Trickplay/320" "$WORK/jf/Items" "$OUT"
T0=$(date +%s)
# served the way Jellyfin serves a library film: the stream, the item with its Trickplay field, one 10x10 tile of
# 320x180 pictures, one every 10 s (12 for the 2 min film); the static server ignores the query
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 \
  "$WORK/jf/Videos/scrubtest/stream.mp4"
ffmpeg -loglevel error -i "$WORK/jf/Videos/scrubtest/stream.mp4" -vf "select=not(mod(n\,250)),scale=320:180,tile=10x10" -frames:v 1 -q:v 5 \
  "$WORK/jf/Videos/scrubtest/Trickplay/320/0.jpg"
echo '{"Trickplay":{"scrubtest":{"320":{"Width":320,"Height":180,"TileWidth":10,"TileHeight":10,"ThumbnailCount":12,"Interval":10000}}}}' \
  > "$WORK/jf/Items/scrubtest"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "film ready in $(( $(date +%s) - T0 )) s"
URL="http://10.0.2.2:8096/jf/Videos/scrubtest/stream.mp4?Static=true&ApiKey=test"
open_player() {
  $A shell am force-stop dev.icaruslab.marquee
  $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.PlayerActivity \
    --es stream "'{\"url\":\"$URL\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\"}'" >/dev/null
  # the controls come up at the start and hide after 6 s; Right then brings up the timeline, focused
  for i in $(seq 1 20); do
    sleep 1
    $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
    UI=$($A shell cat /sdcard/u.xml 2>/dev/null)
    case "$UI" in *"id/controls\""*|"") ;; *"<hierarchy"*) [ $i -ge 4 ] && return 0 ;; esac
  done
}
log() { $A logcat -d -v epoch -s MarqueeScrub:D | grep MarqueeScrub; }
seeks() { log | grep -c " seek " ; }
ms() { date +%s%3N; }
fail=0
check() { if [ "$2" = 1 ]; then echo "PASS $1"; else echo "FAIL $1"; fail=1; fi; }
T1=$(date +%s)
open_player
# where the remote is (printed, so a failure is readable from the job log)
echo "top: $($A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity')"
$A shell input keyevent 22; sleep 0.5
$A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
echo "focus after Right: $($A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'focused="true"' | grep -oE 'resource-id="[^"]*"' | head -3 | tr '\n' ' ')"
echo "log so far:"; $A logcat -d -v epoch -s MarqueeScrub:D AndroidRuntime:E | tail -5
sleep 2

# 3. picture follows the head, no seek yet
$A logcat -c
$A shell input keyevent 22; sleep 0.3
P1=$(log | grep -c "picture at")
$A shell input keyevent 22 22; sleep 0.3
P3=$(log | grep -c "picture at"); S3=$(seeks)
$A exec-out screencap -p > "$OUT/scrub-settle-3.png"
echo "c3: pictures after press 1: $P1, after press 3: $P3, seeks: $S3"
check "3 picture changes between press 1 and press 3, no seek" $([ "$P1" -ge 1 ] && [ "$P3" -gt "$P1" ] && [ "$S3" = 0 ] && echo 1)
sleep 2   # let that scrub settle

# 1. five quick presses: no seek during them, one after the settle
$A logcat -c
$A shell input keyevent 22 22 22 22 22
END=$(ms)
DURING=$(seeks)
sleep 1.8
AFTER=$(seeks)
L=$(log | grep " seek " | tail -1)
echo "c1: seeks right after the presses: $DURING, 1.8 s later: $AFTER; last: $L (presses ended $END)"
H1=$(log | grep " head " | head -1 | awk '{print $NF}'); H5=$(log | grep " head " | tail -1 | awk '{print $NF}'); HN=$(log | grep -c " head ")
TO=$(echo "$L" | awk '{print $NF}')
echo "c1: $HN presses, first head $H1, last head $H5, seek to $TO"
check "1 Right x5: 0 seeks during, exactly 1 after the settle, 25 s on" $([ "$DURING" = 0 ] && [ "$AFTER" = 1 ] && [ "$HN" = 5 ] && [ "$TO" = "$H5" ] && [ $(( H5 - H1 )) = 20000 ] && echo 1)
$A exec-out screencap -p > "$OUT/scrub-settle-1.png"
sleep 1

# 2. three presses then OK: one seek at once
$A logcat -c
$A shell input keyevent 22 22 22; $A shell input keyevent 23
OK=$(ms)
sleep 0.3
NOW=$(seeks)
L=$(log | grep " seek " | tail -1)
SEEK_AT=$(echo "$L" | awk '{print int($1*1000)}')
echo "c2: seeks 0.3 s after OK: $NOW; seek logged at ${SEEK_AT:-none}, OK sent by $OK"
sleep 1.5
TOTAL=$(seeks)
echo "c2: seeks 1.8 s after OK: $TOTAL"
check "2 Right x3 then OK: exactly 1 seek, at once" $([ "$NOW" = 1 ] && [ "$TOTAL" = 1 ] && echo 1)
$A exec-out screencap -p > "$OUT/scrub-settle-2.png"
echo "checks took $(( $(date +%s) - T1 )) s (film $(( T1 - T0 )) s)"
$A logcat -d -v epoch -s MarqueeScrub:D AndroidRuntime:E | tee "$OUT/scrub-settle-log.txt" | tail -20
exit $fail
