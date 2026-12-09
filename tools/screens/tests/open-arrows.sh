#!/usr/bin/env bash
# Arrow keys on the controls right after a video opens (Bikram, 0.2.2: arrows did nothing until Back then OK).
#   1. Right (or Left) as the first key after opening: focus stays on the controls, never on the player view
#   2. Down/Up move between the timeline and the buttons
#   3. #83 guard: no seek while Right is being pressed, one seek once it settles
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
log() { $A logcat -d -s MarqueeFocus:D MarqueeScrub:D | grep -E 'Marquee(Focus|Scrub)' | sed 's/.*Marquee[A-Za-z]*: //'; }
open() {
  $A shell am force-stop dev.icaruslab.marquee
  $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.PlayerActivity \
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
# C. stats overlay off: Right first (brings up the timeline and scrubs), wait past the settle, then Down Up Left Right
open
keys 22
sleep 2
keys 20 19 21 22 22
C_LOG=$(log); echo "--- C (stats off): Right, 2 s, Down Up Left Right Right"; echo "$C_LOG"
$A exec-out screencap -p > "$OUT/open-arrows-C.png"
# D. the same with a quick Right Right first (no wait)
open
keys 22 22 20 19 21
D_LOG=$(log); echo "--- D (stats off): Right Right Down Up Left"; echo "$D_LOG"
stuck() { echo "$1" | grep -qE '^focus player_view|on player_view controls=true' && echo 0 || echo 1; }
check "1 Right first: focus stays on the controls (C)" $(stuck "$C_LOG")
check "1 Right Right first: focus stays on the controls (D)" $(stuck "$D_LOG")
check "2 Up from the buttons reaches the timeline (A)" $(echo "$A_LOG" | sed -n '/^key 19/,$p' | grep -q '^focus seek_line' && echo 1)
check "2 Down from the timeline reaches a button (C)" $(echo "$C_LOG" | sed -n '/^key 20/,$p' | grep -q '^focus ctl_' && echo 1)
check "3 one head, then one seek after the settle (C)" $(echo "$C_LOG" | sed -n '1,/^key 20/p' | awk '/^head/{h++} /^seek/{s++} END{if(h==1&&s==1)print 1}')
check "3 no seek between the two Right presses (D)" $(echo "$D_LOG" | awk '/^head/{h++} /^seek/&&h==1{bad=1} END{if(h>=2&&!bad)print 1}')
echo "checks took $(( $(date +%s) - T1 )) s"
$A logcat -d -s AndroidRuntime:E | tail -5
exit $fail
