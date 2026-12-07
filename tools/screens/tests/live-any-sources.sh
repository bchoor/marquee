#!/usr/bin/env bash
# Source checks for any live stream (Bikram, 2026-12-06: "we are checking multiple sources for those as well, right?";
# /mnt/project-files/live-smooth/general-plan.md G5, G6). Stand-in only: tools/screens/live-cushion-standin.py's /m/
# and /one/ sources, offered by the title page as its test sources (testSources + testOrder, under /s/), so they play
# through Play like a sports event's sources, with no live flag. One emulator at a time.
#  G5 sources 720p English 10 Mbps | 1080p Spanish 10 Mbps | 1080p English 24 Mbps:
#   run 1: found live, 3 sources; sources 2 and 3 checked one at a time after 20 s smooth; "Better source found" offers
#          source 3; OK plays it (the stand-in serves source 3's segments after OK)
#   run 2: the offer, Back stays on source 1; the player's Sources panel then shows the checks ("Checked: 1080p · Spanish · 1.2×")
#  G6 the same on a host allowing one stream (/one/): one 429, no request for source 3, source 1 keeps coming, no stall
set -u
OUT=${OUT:-screens}
PORT=${PORT:-8099}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
mkdir -p "$OUT" "$WORK/h" "$WORK/h1080"
R="$OUT/result-any-sources.txt"
for size in 1280x720:h 1920x1080:h1080; do
  ffmpeg -loglevel error -f lavfi -i testsrc=size=${size%%:*}:rate=25:duration=240 -f lavfi -i sine=frequency=440:duration=240 \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -keyint_min 50 -sc_threshold 0 \
    -b:v 8M -minrate 8M -maxrate 8M -bufsize 4M -x264-params nal-hrd=cbr -c:a aac -b:a 64k \
    -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename "$WORK/${size##*:}/s%d.ts" "$WORK/${size##*:}/all.m3u8" &
done
wait
BASE="http://10.0.2.2:$PORT"
SERVER=
serve() { [ -n "$SERVER" ] && kill $SERVER 2>/dev/null; : > "$WORK/server.log"; python3 "$HERE/live-cushion-standin.py" "$PORT" "$WORK/server.log" "$WORK" </dev/null >/dev/null 2>&1 & SERVER=$!; sleep 1; }
trap 'kill $SERVER 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$R"; }
elog() { $A logcat -d -s MarqueeLive:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
segs_after() { awk -v t="$2" -v p="$1" '$1 > t && index($2, p) == 1 && $2 ~ /\.ts$/' "$WORK/server.log" | wc -l | tr -d ' '; }
# open ORDER: the title page offers these sources in this order (names under /s/) and plays the first
open() {
  serve
  $A shell am force-stop $PKG
  $A logcat -c
  $A shell am start -n $HOME_ACT --es testSources "$BASE" --es testOrder "'$1'" --ez testReset true --es testTitle play >/dev/null
  waitlog "live event with" 60
}
S1=m/720-en-10; S2=m/1080-es-10; S3=m/1080-en-24
ORDER="$S1/index.m3u8,$S2/index.m3u8,$S3/index.m3u8"

# ---- G5 run 1: the offer, OK
open "$ORDER" || { res G5 0 "no live event line: $(elog | tail -5 | tr '\n' ';')"; exit 1; }
waitlog "probe offer source\|probe none better" 70
OKAT=$(date +%s.%N)
$A shell input keyevent 23
sleep 15
L=$(elog); echo "$L" > "$OUT/log-any-sources-1.txt"; cp "$WORK/server.log" "$OUT/server-any-sources-1.log"
EV=$(echo "$L" | grep -o 'live event with.*' | head -1)
ST=$(echo "$L" | grep -c 'probe source [23] of 3 starts after [2-9][0-9] s smooth')
RS=$(echo "$L" | grep -c 'probe source [23] of 3: res')
OFFER=$(echo "$L" | grep -o 'probe offer source.*' | head -1)
TAKEN=$(echo "$L" | grep -o 'probe offer taken.*' | head -1)
N3=$(segs_after "/$S3/" "$OKAT")
if [ -n "$EV" ] && [ "$ST" = 2 ] && [ "$RS" = 2 ] && echo "$OFFER" | grep -q 'probe offer source 3:' && [ -n "$TAKEN" ] && [ "$N3" -ge 3 ]; then
  res G5 1 "OK: $EV; checks started $ST, results $RS; $OFFER; $TAKEN; source 3 segments after OK: $N3"
else res G5 0 "OK: '$EV'; checks started $ST, results $RS; offer '$OFFER'; '$TAKEN'; source 3 segments after OK: $N3"; fi

# ---- G5 run 2: Back stays, and the Sources panel shows the checks
open "$ORDER" || { res G5 0 "run 2: no live event line"; exit 1; }
waitlog "probe offer source\|probe none better" 70
BACKAT=$(date +%s.%N)
$A shell input keyevent 4
sleep 3
STAY=$(elog | grep -o 'probe offer stays.*' | head -1)
# the player menu, Right to its Sources button, OK
$A shell input keyevent 20; sleep 0.8; $A shell input keyevent 20; sleep 1
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
  [ "$($A shell dumpsys activity top | grep -E 'app:id/ctl_' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'ctl_[a-z]+' | head -1)" = ctl_sources ] && break
  $A shell input keyevent 22; sleep 0.4
done
$A shell input keyevent 23; sleep 4
$A exec-out screencap -p > "$OUT/G5-sources-panel.png"
$A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $A exec-out cat /sdcard/ui.xml > "$WORK/ui.xml"
CHK=$(grep -o 'Checked: [^"]*' "$WORK/ui.xml" | sort -u | tr '\n' ';')
N3=$(segs_after "/$S3/" "$BACKAT"); N1=$(segs_after "/$S1/" "$BACKAT")
L=$(elog); echo "$L" > "$OUT/log-any-sources-2.txt"
if [ -n "$STAY" ] && [ "$N3" = 0 ] && [ "$N1" -ge 2 ] && echo "$CHK" | grep -q 'Checked: 1080p · Spanish · 1\.[0-9]×' && echo "$CHK" | grep -q 'Checked: 1080p · English · [23]\.[0-9]×'; then
  res G5 1 "Back: $STAY; source 3 segments after Back $N3, source 1 $N1; Sources panel: $CHK"
else res G5 0 "Back: '$STAY'; source 3 segments after Back $N3, source 1 $N1; Sources panel: '$CHK'"; fi
$A shell input keyevent 4

# ---- G6: a host allowing one stream
open "one/720-en-24/index.m3u8,one/720-en-30/index.m3u8,one/1080-en-30/index.m3u8" || { res G6 0 "no live event line"; exit 1; }
waitlog "refused, no more checks" 60
sleep 15
L=$(elog); echo "$L" > "$OUT/log-any-sources-one.txt"; cp "$WORK/server.log" "$OUT/server-any-sources-one.log"
REF=$(grep -c ' 429 0$' "$WORK/server.log"); AT=$(awk '$3 == 429 {print $1; exit}' "$WORK/server.log")
N3=$(grep -c '/one/1080-en-30/' "$WORK/server.log"); N1=$(segs_after "/one/720-en-24/" "${AT:-0}")
ST=$($A logcat -d -v epoch -s MarqueeLive:D | awk -v t="${AT:-0}" '$1 > t && /, stall$/' | wc -l | tr -d ' ')
if [ "$REF" = 1 ] && [ "$N3" = 0 ] && [ "$N1" -ge 5 ] && [ "$ST" = 0 ]; then res G6 1 "429s $REF; source 3 requests $N3; source 1 segments after the 429: $N1; stalls after: $ST"
else res G6 0 "429s $REF; source 3 requests $N3; source 1 segments after the 429: $N1; stalls after: $ST"; fi

exit $fail
