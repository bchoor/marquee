#!/usr/bin/env bash
# Arrow keys on the controls right after a video opens (Bikram, 0.2.2: arrows did nothing until Back then OK).
#   1. Controls up just after opening: Right moves focus off ctl_play to another control
#   2. Down moves focus out of the button row, Up brings it back
# Uses the same 2 min Jellyfin-style test film as scrub-settle.sh. Prints PASS/FAIL per check.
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
focus() { $A shell dumpsys activity top | grep -E 'app:id/' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'app:id/[a-z_]+' | tail -1; }
fail=0
check() { if [ "$2" = 1 ]; then echo "PASS $1"; else echo "FAIL $1"; fail=1; fi; }
T1=$(date +%s)
$A shell am force-stop com.bchoor.marquee
$A shell am start -n com.bchoor.marquee/com.notdxbi.dxbi.tv.PlayerActivity \
  --es stream "'{\"url\":\"$URL\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\"}'" >/dev/null
sleep 2.5
F0=$(focus); echo "opened: focus $F0"
$A exec-out screencap -p > "$OUT/open-arrows-0.png"
$A shell input keyevent 22; sleep 0.4; F1=$(focus); echo "after Right: $F1"
$A shell input keyevent 21; sleep 0.4; F2=$(focus); echo "after Left: $F2"
$A shell input keyevent 20; sleep 0.4; F3=$(focus); echo "after Down: $F3"
$A shell input keyevent 19; sleep 0.4; F4=$(focus); echo "after Up: $F4"
$A exec-out screencap -p > "$OUT/open-arrows-1.png"
check "1 Right moves focus off the play button" $([ "$F0" = "app:id/ctl_play" ] && [ -n "$F1" ] && [ "$F1" != "$F0" ] && case "$F1" in app:id/ctl_*) echo 1;; esac)
check "2 Down leaves the button row, Up comes back" $([ -n "$F3" ] && [ "$F3" != "$F2" ] && [ "$F4" = "$F2" ] && echo 1)
# reproduce: the same, with Settings > Stream stats overlay on (it opens Stream stats as the video starts)
$A shell am force-stop com.bchoor.marquee
printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" '<map>' '<boolean name="stats_overlay" value="true" />' '</map>' > "$WORK/prefs.xml"
$A shell "run-as com.bchoor.marquee sh -c 'mkdir -p shared_prefs; cat > shared_prefs/marquee.xml'" < "$WORK/prefs.xml"
echo "prefs: $($A shell "run-as com.bchoor.marquee cat shared_prefs/marquee.xml" | grep stats_overlay)"
$A shell am start -n com.bchoor.marquee/com.notdxbi.dxbi.tv.PlayerActivity \
  --es stream "'{\"url\":\"$URL\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\"}'" >/dev/null
sleep 3.5
S0=$(focus); echo "stats on, opened: focus $S0"
$A shell input keyevent 22; sleep 0.4; S1=$(focus); echo "stats on, after Right: $S1"
$A shell input keyevent 20; sleep 0.4; S2=$(focus); echo "stats on, after Down: $S2"
$A exec-out screencap -p > "$OUT/open-arrows-stats.png"
echo "repro (stats overlay on): focus moved on Right: $([ "$S1" != "$S0" ] && echo yes || echo no)"
echo "checks took $(( $(date +%s) - T1 )) s"
$A logcat -d -s AndroidRuntime:E | tail -5
exit $fail
