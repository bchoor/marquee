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
fail=0
check() { if [ "$2" = 1 ]; then echo "PASS $1"; else echo "FAIL $1"; fail=1; fi; }
log() { $A logcat -d -s MarqueeFocus:I | grep MarqueeFocus | sed 's/.*MarqueeFocus: //'; }
open() {
  $A shell am force-stop com.bchoor.marquee
  $A shell am start -n com.bchoor.marquee/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"$URL\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\"}'" >/dev/null
  sleep 4
  $A logcat -c
}
keys() { for k in "$@"; do $A shell input keyevent $k; sleep 0.4; done; }
T1=$(date +%s)

# A. stats overlay off: Down brings up the controls, then Right, Left, Down, Up
open
keys 20 22 21 20 19
A_LOG=$(log); echo "--- A (stats off): Down Right Left Down Up"; echo "$A_LOG"
$A exec-out screencap -p > "$OUT/open-arrows-A.png"
# 1: after the Right, focus is on a control button other than play
check "1 Right moves focus off the play button" $(echo "$A_LOG" | sed -n '/^key 22/,$p' | sed -n '2,/^key/p' | grep -qE '^focus ctl_' && echo "$A_LOG" | sed -n '/^key 22/,/^key 21/p' | grep -E '^focus ctl_' | grep -vq ctl_play && echo 1)
# 2: the Down after Left leaves the button row and Up comes back
check "2 Down leaves the button row, Up comes back" $(echo "$A_LOG" | awk '/^key 20/{n++} n==2&&/^focus/{d=$2} /^key 19/{u=1} u&&/^focus/{up=$2} END{if(d!=""&&up!=""&&d!=up)print 1}')

# B. Settings > Stream stats overlay on (Stream stats opens as the video starts): Right, Down, then Back, OK, Right
$A shell am force-stop com.bchoor.marquee
printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" '<map>' '<boolean name="stats_overlay" value="true" />' '</map>' > "$WORK/prefs.xml"
$A shell "run-as com.bchoor.marquee sh -c 'mkdir -p shared_prefs; cat > shared_prefs/marquee.xml'" < "$WORK/prefs.xml"
open
keys 22 20
$A exec-out screencap -p > "$OUT/open-arrows-B.png"
keys 4 23 22
B_LOG=$(log); echo "--- B (stats on): Right Down, then Back OK Right"; echo "$B_LOG"
echo "B: focus changes before Back: $(echo "$B_LOG" | sed -n '1,/^key 4 /p' | grep -c '^focus'), after Back+OK: $(echo "$B_LOG" | sed -n '/^key 4 /,$p' | grep -c '^focus')"
echo "checks took $(( $(date +%s) - T1 )) s"
$A logcat -d -s AndroidRuntime:E | tail -5
exit $fail
