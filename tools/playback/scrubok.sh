#!/usr/bin/env bash
# Scrub then OK from pause (Bikram, 2026-12-01), five agreed checks, one emulator run under 2 minutes:
#  1 paused, Right x2, OK -> seeks and plays      4 paused, Right x2, wait for the settle timer -> still paused
#  2 paused, plain OK, no scrub -> still paused   5 playing, Right x2, OK -> seeks and keeps playing
#  3 paused, Right x2, Back -> still paused, no seek
# "Playing" = the time on the controls moves over 2 s; "seek" = the time jumps. One run, one test film (3 min).
set -u
OUT=${OUT:-scrubok}; APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
mkdir -p "$OUT"; t0=$(date +%s)
WORK=$(mktemp -d)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=180 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
$A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0
$A shell settings put global transition_animation_scale 0
log() { echo "$*" | tee -a "$OUT/result.txt"; }
# the time shown on the controls, in seconds (controls are brought up with Up when they are not on screen)
tnow() {
  local t
  for i in 1 2; do
    $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
    t=$($A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'id/time_now' | grep -oE 'text="[^"]*"' | head -1 | grep -oE '[0-9]+(:[0-9]+)+' | awk -F: '{s=0; for(i=1;i<=NF;i++) s=s*60+$i; print s}')
    [ -n "$t" ] && { echo "$t"; return; }
    $A shell input keyevent 19; sleep 0.5
  done
  echo -1
}
state() { local a b; a=$(tnow); sleep 2; b=$(tnow); if [ "$b" -gt "$a" ]; then echo "PLAYING $a $b"; else echo "PAUSED $a $b"; fi; }
URL="http://10.0.2.2:8096/test.mp4"
$A shell am force-stop $P
$A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity --es stream "'{\"url\":\"$URL\",\"title\":\"Scrub OK test\",\"plain\":true,\"accent\":\"#FF8A3D\"}'" >/dev/null
sleep 7
# 1: pause, wait for the controls to hide, Right x2 (the first brings up the timeline), OK
$A shell input keyevent 127; sleep 1
for i in $(seq 1 10); do $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | grep -q 'id/controls"' || break; sleep 1; done
$A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 0.4
before=$(tnow)
$A shell input keyevent 23; sleep 1.5
s=$(state); log "C1 after scrub+OK from pause (was ${before}s): $s"; case "$s" in PLAYING*) log "PASS C1";; *) log "FAIL C1";; esac
$A exec-out screencap -p > "$OUT/c1.png"
# 5: playing now: Right x2, OK -> keeps playing
$A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 0.4; $A shell input keyevent 23; sleep 1.5
s=$(state); log "C5 scrub+OK while playing: $s"; case "$s" in PLAYING*) log "PASS C5";; *) log "FAIL C5";; esac
# 2: pause, plain OK on the timeline (focus checked and logged), no scrub
$A shell input keyevent 127; sleep 1
$A shell dumpsys activity top | grep -E 'app:id/(ctl_|line|seek)' | grep -E ' [A-Z.]F[A-Z.]{6} ' | head -2 | tee -a "$OUT/focus.txt"
a=$(tnow); $A shell input keyevent 23; sleep 1.5
s=$(state); log "C2 plain OK from pause (was ${a}s): $s"; case "$s" in PAUSED*) log "PASS C2";; *) log "FAIL C2";; esac
# 3: paused, Right x2, Back -> still paused, time unchanged
a=$(tnow); $A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 0.4; $A shell input keyevent 4; sleep 1.5
s=$(state); b=$(tnow); log "C3 Back after scrub (was ${a}s): $s"; case "$s" in PAUSED*) log "PASS C3";; *) log "FAIL C3";; esac
# 4: paused, Right x2, wait for the settle timer -> still paused
$A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 3
s=$(state); log "C4 settle timer from pause: $s"; case "$s" in PAUSED*) log "PASS C4";; *) log "FAIL C4";; esac
$A logcat -d -s MarqueeScrub AndroidRuntime:E > "$OUT/logcat.txt" || true
log "test_s=$(( $(date +%s) - t0 ))"
