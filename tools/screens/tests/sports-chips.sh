#!/usr/bin/env bash
# Sports sources sidebar chips and hold OK (Bikram, 2026-12-07 21:12-21:13 UTC), stand-ins only (PLAYBACK=1 PROBE=1).
#  K1 rows show a number chip and a language chip (EN for English, RU for Russian), no "Source N", and the footer hint
#  K2 hold OK on source 3 checks it again (a check of source 3 starts) and does not tune it
#  K3 a plain OK on source 3 (its check passed just now) tunes it at once
#  K4 a plain OK on source 2 (Feed X, broken) keeps source 3 playing while 2 is checked, and stays when the check fails
#     (Bikram, 2026-12-07 card "Switch only when it works")
set -u
OUT=${OUT:-sports-chips}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18523}
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=300 -c:v libx264 -preset ultrafast -g 50 -keyint_min 50 -sc_threshold 0 -pix_fmt yuv420p -f hls -hls_time 2 -hls_list_size 0 "$WORK/live.m3u8"
PLAYBACK=1 PROBE=1 python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
API=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { cat "$WORK/app.log" 2>/dev/null; }
waitlog() { local u=$(( $(date +%s) + $2 )) l=""; while [ "$(date +%s)" -lt "$u" ]; do l=$(log | tail -n +"${3:-1}" | grep -E "$1" | tail -1); [ -n "$l" ] && break; sleep 0.3; done; echo "$l"; }
mark() { log | wc -l | tr -d ' '; }
key() { $A shell input keyevent "$@"; sleep 1; }

$A shell pm clear $PKG >/dev/null
$A logcat -c; : > "$WORK/app.log"; $A logcat -s MarqueeSportsLive:D MarqueeLive:D >> "$WORK/app.log" 2>/dev/null & LC=$!
trap 'kill $PS $LC 2>/dev/null' EXIT

$A shell am start -f 0x10008000 -n $HOME_ACT --es testStremio $API --es page sports --es testSportsGame nuvio_sport_phi-dal >/dev/null
waitlog "first picture Eagles @ Cowboys" 25 >/dev/null; sleep 6   # the checks of sources 2 and 3 answer

# --- K1: Left (games) then Right (sources)
m=$(mark); key 21; key 22
r1=$(waitlog "sources rows \|" 5 "$m")
res K1 $(echo "$r1" | grep -q '(1) \[EN\] ' && echo "$r1" | grep -q '(3) \[RU\] ' && ! echo "$r1" | grep -q 'Source [0-9]' && echo "$r1" | grep -q 'footer OK Play · Hold OK Re-check' && echo 1 || echo 0) "${r1##*sources rows }"

# --- K2: Down twice to source 3, hold OK
key 20; key 20
m=$(mark); $A shell input keyevent --longpress 23; sleep 4
c2=$(log | tail -n +"$m" | grep -E 'recheck source 3|probe source 3 of 3 starts' | tr '\n' ' ')
t2=$(log | tail -n +"$m" | grep -c 'tune Eagles @ Cowboys source 3')
res K2 $(echo "$c2" | grep -q 'recheck source 3' && echo "$c2" | grep -q 'probe source 3 of 3 starts' && [ "$t2" = 0 ] && echo 1 || echo 0) "lines: $c2; tunes of source 3: $t2"

# --- K3: plain OK on source 3 tunes it
m=$(mark); $A shell input keyevent 23
t3=$(waitlog "tune Eagles @ Cowboys source 3" 6 "$m")
res K3 $([ -n "$t3" ] && echo 1 || echo 0) "'${t3##*MarqueeSportsLive: }'"

# --- K4: panel again, Up to source 2, OK
sleep 4; m=$(mark); key 21; key 22; key 19
$A shell input keyevent 23
k4=$(waitlog "pick source 2: no answer" 20 "$m")
c4=$(log | tail -n +"$m" | grep -o 'pick source 2: checking first' | head -1)
t4=$(log | tail -n +"$m" | grep -c 'tune Eagles @ Cowboys source 2')
res K4 $([ -n "$c4" ] && [ -n "$k4" ] && [ "$t4" = 0 ] && echo 1 || echo 0) "'$c4'; '${k4##*MarqueeSportsLive: }'; tunes of source 2: $t4"

cp "$WORK/app.log" "$OUT/logcat.txt"; cp "$WORK/standin.log" "$OUT/standin.log"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
