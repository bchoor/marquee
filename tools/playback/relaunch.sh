#!/usr/bin/env bash
# Three agreed checks (Bikram, 2026-11-29: after a crash or an install, Marquee goes back to the video that
# was playing and resumes where it stopped), under 2 minutes:
#  R1 an episode playing from 1:01 for 8 s, the APK installed over it, Marquee launched from the TV's home:
#     within 6 s the player is open on that episode and source, and 8 s later its spot is past the kept one by at most 12 s
#  R2 the same after a force-stop (a crash)
#  R3 play, Back (a normal stop), launch: Home opens, not the player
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
src() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | grep -o "last_source:tt0903747:1:$1\">[^<]*" | cut -d'>' -f2; }
play() { $A shell am force-stop $PKG; $A shell am start -n $HOME_ACT --es testPlay "$URL" --ei testEp "$1" --es testFile "test.$2.mp4" --el testFrom 61000 >/dev/null; sleep 8; }
launch() { $A shell am start -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER -n $HOME_ACT >/dev/null; }
top() { $A shell dumpsys activity activities | grep -m1 'mResumedActivity\|ResumedActivity:' ; }
# check NAME EP FILE: launched after the app died, the player must come back on that episode and source
check() {
  local k s a t i
  k=$(spot "$2"); s=$(src "$2")
  launch
  t=""; for i in 1 2 3 4 5 6; do sleep 1; t=$(top); case "$t" in *PlayerActivity*) break;; esac; done
  sleep 8; a=$(spot "$2")
  $A shell input keyevent 4; sleep 1
  if case "$t" in *PlayerActivity*) true;; *) false;; esac && [ "$s" = "test.$3.mp4" ] && [ "$a" -gt "$k" ] && [ "$a" -le $(( k + 12 )) ]; then
    log "PASS $1: player back in ${i}s on $s, kept ${k}s, 8 s later ${a}s"
  else log "FAIL $1: top='$t' source=$s kept ${k}s, 8 s later ${a}s"; fi
}
$A shell am start -n $HOME_ACT --es testSources "http://10.0.2.2:8096" >/dev/null; sleep 3
T0=$(date +%s)
# R1 install over the app mid-episode
play 3 720p; $A install -r "$APK" >/dev/null; check R1 3 720p
# R2 force-stop mid-episode
play 4 1080p; $A shell am force-stop $PKG; check R2 4 1080p
# R3 a normal stop
play 5 1080p; $A shell input keyevent 4; sleep 2; $A shell am force-stop $PKG
launch; sleep 4; t=$(top)
case "$t" in *PlayerActivity*) log "FAIL R3: the player opened after a normal stop";; *HomeActivity*) log "PASS R3: Home opened after a normal stop";; *) log "FAIL R3: top='$t'";; esac
log "test took $(( $(date +%s) - T0 )) s"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
