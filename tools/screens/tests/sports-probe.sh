#!/usr/bin/env bash
# Sports source checks and failover (Bikram, 2026-12-07 18:55 PT, his mechanism), stand-ins only (PLAYBACK=1 PROBE=1).
#  P1 a game with one source just plays it: no checks
#  P2 several sources: the first one grabbed plays (English 720p before Russian 1080p) and checks of the rest start at once
#  P3 the playing source fails: the next is tried, one whose check failed is skipped (X), so R plays
#  P4 back to a game after over a minute: its sources are kept (no new search before it plays)
#  P5 a failed check counts for 5 min only (90 s here, debug.marquee.probebad), then that source is checked again
set -u
OUT=${OUT:-sports-probe}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18521}
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=300 -c:v libx264 -preset ultrafast -g 50 -keyint_min 50 -sc_threshold 0 -pix_fmt yuv420p -f hls -hls_time 2 -hls_list_size 0 "$WORK/live.m3u8"
PLAYBACK=1 PROBE=1 python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
API=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { cat "$WORK/app.log" 2>/dev/null; }
waitlog() { local u=$(( $(date +%s) + $2 )) l=""; while [ "$(date +%s)" -lt "$u" ]; do l=$(log | tail -n +"${3:-1}" | grep -E "$1" | tail -1); [ -n "$l" ] && break; sleep 0.3; done; echo "$l"; }
mark() { log | wc -l | tr -d ' '; }
# a new task each time (the app process and its kept sources stay); a plain am start only reaches the open activity
open_game() { $A shell am start -f 0x10008000 -n $HOME_ACT --es testStremio $API --es page sports --es testSportsGame "nuvio_sport_$1" >/dev/null; }

$A shell pm clear $PKG >/dev/null
$A shell setprop debug.marquee.probebad 90
$A logcat -c; : > "$WORK/app.log"; $A logcat -s MarqueeSportsLive:D MarqueeLive:D >> "$WORK/app.log" 2>/dev/null & LC=$!
trap 'kill $PS $LC 2>/dev/null' EXIT

# --- P1: Soccer game 1 (one source)
m=$(mark); open_game sc1
f1=$(waitlog "first picture Soccer game 1" 20 "$m"); sleep 8
p1=$(log | tail -n +"$m" | grep -c 'probe ')
res P1 $([ -n "$f1" ] && [ "$p1" = 0 ] && echo 1 || echo 0) "picture '${f1##*game 1 }'; checks while playing: $p1"

# --- P2: Eagles @ Cowboys (3 sources)
m=$(mark); open_game phi-dal
t2=$(waitlog "tune Eagles @ Cowboys source" 20 "$m"); f2=$(waitlog "first picture Eagles @ Cowboys" 20 "$m")
p2=$(waitlog "probe source [0-9] of 3 starts" 10 "$m"); x2=$(waitlog "probe source [0-9] of 3: .*failed" 20 "$m")
res P2 $(echo "$t2" | grep -q "(Feed E 720p English)" && echo "$p2" | grep -q "after 0 s smooth" && echo 1 || echo 0) "tuned '${t2##*Cowboys }'; first check '${p2##*probe }'; failed check '${x2##*probe }'"

# --- P3: E dies; X (its check failed) is skipped, R plays
touch "$WORK/dies"; m=$(mark)
t3=$(waitlog "tune Eagles @ Cowboys source" 60 "$m"); sleep 3
tx=$(log | tail -n +"$m" | grep -c 'tune Eagles @ Cowboys .*Feed X')
res P3 $(echo "$t3" | grep -q "(Feed R 1080p" && [ "$tx" = 0 ] && echo 1 || echo 0) "after E failed: tuned '${t3##*Cowboys }'; Feed X tuned $tx time(s)"
rm -f "$WORK/dies"

# --- P5: X's failed check expires (90 s here): X is checked again
m5=$(mark)
r5=$(waitlog "probe source 2 of 3 starts" 120 "$m5")
res P5 $([ -n "$r5" ] && echo 1 || echo 0) "X checked again after its failed check expired: '${r5##*probe }'"

# --- P4: another game, 65 s, back to Eagles: no search before it plays
open_game sc1; sleep 65
m=$(mark); open_game phi-dal
t4=$(waitlog "tune Eagles @ Cowboys source" 20 "$m")
s4=$(log | tail -n +"$m" | grep -c 'fetch Eagles @ Cowboys (picked)\|sources for Eagles')
res P4 $([ -n "$t4" ] && [ "$s4" = 0 ] && echo 1 || echo 0) "back after 65 s: tuned '${t4##*Cowboys }'; searches before playing: $s4"

$A shell setprop debug.marquee.probebad "''"
cp "$WORK/app.log" "$OUT/logcat.txt"; cp "$WORK/standin.log" "$OUT/standin.log"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
