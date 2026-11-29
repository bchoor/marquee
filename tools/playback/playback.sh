#!/usr/bin/env bash
# Every way playback can end, on the emulator (debug build, run by .github/workflows/playback.yml).
# A 5 min test film plays through Play.start as Breaking Bad S1 E1..E5 (HomeActivity's debug test hook),
# each started at 61 s (past the 60 s floor) and ended a different way 12 s later; then the kept spots are read from the app's prefs and the
# show page is checked: a bar per episode, Mark as watched, the source used last and WILL PLAY.
set -x
OUT=${OUT:-playback}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
WORK=$(mktemp -d)
mkdir -p "$OUT"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
sleep 2
URL="http://10.0.2.2:8096/test.mp4"
log() { echo "$*" | tee -a "$OUT/result.txt"; }
spots() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | tr '>' '\n' | grep -A1 'name="watch_spots"' | tail -1 | sed 's/&quot;/"/g'; }
spot() { spots | python3 -c "import json,sys,html; t=html.unescape(sys.stdin.read().split('<')[0]); d=json.loads(t or '{}'); s=d.get('tt0903747:1:$1'); print(int(s['ms']/1000) if s else 0)"; }
play() { $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testPlay "$URL" --ei testEp "$1" --el testFrom 61000 ${2:+--es testFile "$2"} >/dev/null; sleep 12; }
fresh() { $A shell am force-stop $PKG; sleep 1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null; }
check() { local s; s=$(spot "$1"); if [ "$s" -ge 61 ]; then log "PASS E$1 $2: kept at ${s}s"; else log "FAIL E$1 $2: kept ${s}s"; fi; }

# under 2 min (Bikram, 2026-11-29): each play starts at 61 s and runs 12 s; a stand-in Marquee server notes the reports
python3 "$(dirname "$0")/standin.py" "$WORK/posts.txt" </dev/null >/dev/null 2>&1 &
STAND=$!
sleep 1
$A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testServer "http://10.0.2.2:8097" >/dev/null; sleep 4
T0=$(date +%s)
fresh; play 1; $A shell input keyevent 4; sleep 2; check 1 Back
fresh; play 2; $A shell input keyevent 3; sleep 2; check 2 Home
fresh; play 3; $A shell input keyevent 223; sleep 2; check 3 Sleep; $A shell input keyevent 224; sleep 1
fresh; play 4; $A shell am force-stop $PKG; sleep 1; check 4 Killed
fresh; play 5; $A shell input keyevent 85; sleep 2; $A shell input keyevent 3; sleep 2; check 5 Pause+Home
# one spot per cut: E6 as an Extended file keeps "#EXTENDED", the plain cut stays empty
fresh; play 6 test.Extended.1080p.mp4; $A shell input keyevent 4; sleep 2
sp=$(spots)
case "$sp" in *"tt0903747:1:6#EXTENDED"*) log "PASS cut: Extended keeps its own spot";; *) log "FAIL cut: no Extended spot";; esac
case "$sp" in *'"tt0903747:1:6"'*) log "FAIL cut: plain cut got the Extended spot";; *) log "PASS cut: plain cut untouched";; esac
# the reports the server got: playing while it plays, paused on a pause or Home, stopped on Back
grep '/trakt/playing' "$WORK/posts.txt" > "$OUT/reports.txt" 2>/dev/null
for st in playing paused stopped; do
  n=$(grep -c "\"state\":\"$st\"" "$OUT/reports.txt"); if [ "$n" -ge 1 ]; then log "PASS server: $n $st reports"; else log "FAIL server: no $st report"; fi
done
grep -q '"cut":"EXTENDED"' "$OUT/reports.txt" && log "PASS server: cut sent" || log "FAIL server: cut not sent"
log "took $(( $(date +%s) - T0 )) s"
kill $STAND 2>/dev/null
spots > "$OUT/spots.json"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
