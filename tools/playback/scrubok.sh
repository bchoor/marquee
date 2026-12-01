#!/usr/bin/env bash
# Scrub then OK from pause (Bikram, 2026-12-01), five agreed checks, one emulator run under 2 minutes:
#  1 paused, Right x2, OK -> seeks and plays      4 paused, Right x2, wait for the settle timer -> seeks and plays
#  2 paused, plain OK, no scrub -> still paused   5 playing, Right x2, OK -> seeks and keeps playing
#  3 paused, Right x2, Back -> still paused, no seek
# "Playing" = the picture changes over 2 s; "seek" = a MarqueeScrub "seek" log line. One run, one test film (3 min).
set -u
OUT=${OUT:-scrubok}; APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
mkdir -p "$OUT"; t0=$(date +%s)
WORK=$(mktemp -d)
mkdir -p "$WORK/emby/Videos/scrubtest"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=180 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/emby/Videos/scrubtest/stream.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
$A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0
$A shell settings put global transition_animation_scale 0
log() { echo "$*" | tee -a "$OUT/result.txt"; }
# "playing" = the picture changes over 2 s (the test film counts on screen); "paused" = two identical screenshots
shot() { $A exec-out screencap -p | md5sum | cut -c1-12; }
state() { local a b; a=$(shot); sleep 2; b=$(shot); if [ "$a" != "$b" ]; then echo "PLAYING"; else echo "PAUSED"; fi; }
focused() { $A shell dumpsys activity top | grep -E 'app:id/' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'id/[a-z_]+' | head -1; }
# Up moves the focus from the buttons to the timeline (the line); logged so the log shows where the keys went
toline() { for i in 1 2 3 4; do [ "$(focused)" = id/seek_line ] && break; $A shell input keyevent 19; sleep 0.4; done; log "focus: $(focused)"; }
raw() { $A shell dumpsys activity top | grep -E "app:id/" | sed "s/^ *//" | cut -c1-110 | head -${1:-14} | while read -r l; do log "RAW $l"; done; }
seeks() { $A logcat -d -s MarqueeScrub | grep -c " seek "; }
URL="http://10.0.2.2:8096/emby/Videos/scrubtest/stream.mp4?Static=true&api_key=test"
$A shell am force-stop $P
$A logcat -c
# the debug hook that tools/playback/playback.sh uses plays the film as an episode, from 5 s, through Play.start
$A shell am start -n $P/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testPlay "$URL" --ei testEp 1 --el testFrom 5000 --ei testDeadAfterMs 600000 >/dev/null
sleep 9
# what is on screen (diagnostics for the log): ids, text and focus of the nodes
diag() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; echo "DIAG $1: playing=$(state) nodes: $($A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep -oE '(resource-id|text|focused)="[^"]+"' | grep -v '=\"false' | grep -E 'id/|focused="true"' | sed 's#com.bchoor.marquee:id/##' | tr '\n' ' ' | cut -c1-600)"; $A logcat -d -s MarqueeScrub AndroidRuntime:E ExoPlayerImplInternal:E | tail -3; $A logcat -d | grep -E "FATAL|PlayerActivity" | tail -3; }
diag start
# 1: pause (the controls come up), focus the timeline, Right x2, OK
top() { log "TOP $1: $($A shell dumpsys activity activities | grep -m1 -E "ResumedActivity" | cut -c1-140)"; }
$A logcat -d | grep -E "dead:|MarqueeFallback" | tail -5 | while read -r l; do log "DEAD $l"; done
top beforePause
# the debug hook leaves the Sources panel over the player: Back closes it (only while it is the top screen)
for i in 1 2; do $A shell dumpsys activity activities | grep -m1 ResumedActivity | grep -q SourcesOverlay && { $A shell input keyevent 4; sleep 1; }; done
top afterOverlay
$A shell input keyevent 127; sleep 1
top afterPause
toline
top afterToline
$A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 0.4
top afterRights
$A logcat -d | grep -E "FATAL|Process .* has died|PlayerActivity.*(finish|onDestroy)|Force finishing|ANR" | tail -5 | while read -r l; do log "LOG $l"; done
diag afterRights
before=$(seeks)
$A shell input keyevent 23; sleep 1.5
s=$(state); log "C1 after scrub+OK from pause (seeks ${before} -> $(seeks)): $s"; [ "$(seeks)" -gt "$before" ] || s=NOSEEK; case "$s" in PLAYING) log "PASS C1";; *) log "FAIL C1";; esac
$A exec-out screencap -p > "$OUT/c1.png"
# 5: playing now: Right x2, OK -> keeps playing
$A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 0.4; $A shell input keyevent 23; sleep 1.5
s=$(state); log "C5 scrub+OK while playing: $s"; case "$s" in PLAYING) log "PASS C5";; *) log "FAIL C5";; esac
# 2: pause, plain OK on the timeline (focus checked and logged), no scrub
$A shell input keyevent 127; sleep 1
$A shell dumpsys activity top | grep -E 'app:id/(ctl_|line|seek)' | grep -E ' [A-Z.]F[A-Z.]{6} ' | head -2 | tee -a "$OUT/focus.txt"
a=$(seeks); $A shell input keyevent 23; sleep 1.5
s=$(state); log "C2 plain OK from pause (seeks ${a} -> $(seeks)): $s"; [ "$a" = "$(seeks)" ] || s=SEEKED; case "$s" in PAUSED) log "PASS C2";; *) log "FAIL C2";; esac
# 3: paused, Right x2, Back -> still paused, time unchanged
toline; a=$(seeks); $A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 0.4; $A shell input keyevent 4; sleep 1.5
s=$(state); log "C3 Back after scrub (seeks ${a} -> $(seeks)): $s"; [ "$a" = "$(seeks)" ] || s=SEEKED; case "$s" in PAUSED) log "PASS C3";; *) log "FAIL C3";; esac
$A shell input keyevent 127; sleep 1; toline
c4=$(seeks)
# 4: paused, Right x2, wait for the settle timer -> seeks and plays (Bikram, 2026-12-01)
$A shell input keyevent 22; sleep 0.4; $A shell input keyevent 22; sleep 3
s=$(state); log "C4 settle timer from pause (seeks ${c4} -> $(seeks)): $s"; [ "$(seeks)" -gt "$c4" ] || s=NOSEEK; case "$s" in PLAYING) log "PASS C4";; *) log "FAIL C4";; esac
$A logcat -d -s MarqueeScrub AndroidRuntime:E > "$OUT/logcat.txt" || true
log "test_s=$(( $(date +%s) - t0 ))"
