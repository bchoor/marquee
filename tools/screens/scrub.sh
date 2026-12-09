#!/usr/bin/env bash
# The scrub card on the emulator: serves a 3 min test film and its preview file (BIF, a picture every 10 s)
# from the CI host the way Emby does (/emby/Videos/<id>/stream and /index.bif), opens the player on it,
# and screenshots the timeline while Right is pressed and held. Runs inside the emulator step, after the walk.
set -x
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
WORK=$(mktemp -d)
mkdir -p "$WORK/emby/Videos/scrubtest" "$WORK/frames" "$OUT"
# testsrc counts the seconds on the picture, so each preview must show its own time
ffmpeg -loglevel error -f lavfi -i testsrc=size=1280x720:rate=25:duration=180 -c:v libx264 -pix_fmt yuv420p -g 50 \
  "$WORK/emby/Videos/scrubtest/stream.mp4"
ffmpeg -loglevel error -i "$WORK/emby/Videos/scrubtest/stream.mp4" -vf "select=not(mod(n\,250)),scale=320:180" -vsync vfr -q:v 5 "$WORK/frames/%05d.jpg"
python3 - "$WORK/frames" "$WORK/emby/Videos/scrubtest/index.bif" <<'PY'
import os, struct, sys
frames = sorted(os.listdir(sys.argv[1]))
pics = [open(os.path.join(sys.argv[1], f), 'rb').read() for f in frames]
head = b'\x89BIF\r\n\x1a\n' + struct.pack('<III', 0, len(pics), 10000) + bytes(44)
at = 64 + (len(pics) + 1) * 8
index = b''
for i, p in enumerate(pics):
    index += struct.pack('<II', i, at); at += len(p)
index += struct.pack('<II', 0xFFFFFFFF, at)
open(sys.argv[2], 'wb').write(head + index + b''.join(pics))
PY
# the server ignores the query; the address keeps the Emby shape so ScrubThumbs finds the BIF
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
# (no open pipe may outlive this script, or the emulator step waits for it forever)
trap 'kill $SERVER 2>/dev/null' EXIT
sleep 2
URL="http://10.0.2.2:8096/emby/Videos/scrubtest/stream.mp4?Static=true&api_key=test"
$A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.PlayerActivity \
  --es stream "'{\"url\":\"$URL\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\"}'"
sleep 12
shot() { $A exec-out screencap -p > "$OUT/$1.png"; echo "$1"; }
shot scrub-0-playing
# wait for the controls to hide by themselves (no controls node on screen): Right then brings up the timeline, focused
for i in $(seq 1 12); do
  $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
  UI=$($A shell cat /sdcard/u.xml 2>/dev/null)
  case "$UI" in
    *"id/controls\""*) echo "try $i: controls up" >> "$OUT/scrub-state.txt"; sleep 1 ;;
    *"<hierarchy"*) echo "try $i: controls hidden" >> "$OUT/scrub-state.txt"; break ;;
    *) echo "try $i: no dump" >> "$OUT/scrub-state.txt"; sleep 1 ;;
  esac
done
shot scrub-0b-hidden
$A shell input keyevent 22; sleep 0.3
$A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
$A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'focused="true"' >> "$OUT/scrub-state.txt" || echo "no focused node" >> "$OUT/scrub-state.txt"
# eight quick presses: the card follows the head and stays up a moment after the last
$A shell input keyevent 22 22 22 22 22 22 22 22; shot scrub-1-moved
sleep 0.5; shot scrub-2-after
sleep 3; shot scrub-3-gone
# single taps: each shows the card for a moment after it is let go
$A shell input keyevent 22; sleep 0.3; shot scrub-4-tap
$A shell input keyevent 21 21 21 21 21 21; sleep 0.3; shot scrub-5-back
# the stats overlay: bring up the controls, walk Right to the stats button (checked by focus, not by count), open it
focused() { $A shell dumpsys activity top | grep -E 'app:id/ctl_' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'ctl_[a-z]+' | head -1; }
$A shell input keyevent 20; sleep 0.7
for i in $(seq 1 8); do [ "$(focused)" = ctl_stats ] && break; $A shell input keyevent 22; sleep 0.4; done
echo "stats button focus: $(focused)" >> "$OUT/scrub-state.txt"
$A shell input keyevent 23; sleep 3; shot stats-1-connection
$A shell input keyevent 4; sleep 0.5
$A logcat -d -s AndroidRuntime:E > "$OUT/scrub-logcat.txt" || true
