#!/usr/bin/env bash
# Two agreed checks (Bikram, 2026-11-29: an install over the app mid-episode lost the spot), under 2 minutes:
#  K1 an episode playing from 1:01 for 8 s, then the APK installed over the running app: the spot is kept (61 s or more)
#  K2 after that, and after a force-stop mid-episode: Resume on the show page (OK on the episode) starts within
#     5 s of the kept spot. Read as the spot 8 s into Resume: past the kept one and at most 12 s on (from 0 it never moves,
#     as spots under 60 s are not kept).
set -x
OUT=${OUT:-playback}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
FILES=$!
trap 'kill $FILES 2>/dev/null' EXIT
sleep 1
URL="http://10.0.2.2:8096/test.mp4"
log() { echo "$*" | tee -a "$OUT/result.txt"; }
spot() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | tr '>' '\n' | grep -A1 'name="watch_spots"' | tail -1 | python3 -c "import json,sys,html; t=html.unescape(sys.stdin.read().split('<')[0]); d=json.loads(t or '{}'); s=d.get('tt0903747:1:$1'); print(int(s['ms']/1000) if s else 0)"; }
play() { $A shell am force-stop $PKG; $A shell am start -n $HOME_ACT --es testPlay "$URL" --ei testEp "$1" --el testFrom 61000 >/dev/null; sleep 8; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null; }
# resume EP: open the show page, wait for its sources, OK on the focused episode, play 8 s, Back
resume() {
  $A shell am force-stop $PKG; $A shell am start -n $HOME_ACT --ez testOpen true >/dev/null
  for i in 1 2 3 4 5 6; do sleep 1; dump > "$OUT/show$1.xml"; grep -q 'test.1080p.mp4' "$OUT/show$1.xml" && break; done
  $A shell input keyevent 23; sleep 8; $A shell input keyevent 4; sleep 1
}
k2() { local a; a=$(spot "$1"); if [ "$a" -gt "$2" ] && [ "$a" -le $(( $2 + 12 )) ]; then log "PASS K2 $3: E$1 kept ${2}s, 8 s into Resume ${a}s"; else log "FAIL K2 $3: E$1 kept ${2}s, 8 s into Resume ${a}s"; fi; }

$A shell am start -n $HOME_ACT --es testSources "http://10.0.2.2:8096" >/dev/null; sleep 3
T0=$(date +%s)
# K1
play 1
$A install -r "$APK" >/dev/null
k1=$(spot 1)
if [ "$k1" -ge 61 ]; then log "PASS K1: install over the app kept E1 at ${k1}s"; else log "FAIL K1: install over the app kept E1 at ${k1}s"; fi
# K2 after the install
resume 1; k2 1 "$k1" "after install"
# K2 after a force-stop (E1 again: the show page opens on the newest episode)
play 1; $A shell am force-stop $PKG; f=$(spot 1)
resume 1b; k2 1 "$f" "after force-stop"
log "test took $(( $(date +%s) - T0 )) s"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
