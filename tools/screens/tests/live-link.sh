#!/usr/bin/env bash
# Live TV connection stats (Bikram, 2026-12-06: "the indicators for a slow connection is not based on buffer size";
# /mnt/project-files/live-smooth/criteria.md C1-C3). Stand-in only: tools/screens/live-cushion-standin.py with a paced
# line, channel 1 (HLS with clock times, 2 s segments of about 8 Mbps video). Run one emulator at a time (load matters).
#  C1 the line gives 15, 15, 15, 2, 0 Mbps a second in turn (9.4 on average): over 60 s of play, every Connection
#     verdict is Smooth or Spiky, never Slow, and no stall
#  C2 the line gives a steady 4 Mbps: after 20 s, the verdict is Slow and Delivery is under 1.0x
#  C3 on the spiky line, Stats > Connection (its rows as logged when the panel draws them, plus a screenshot) shows Cushion, Longest gap and Delivery (the 30 s row became the L1-L4 chart); Delivery's median
#     and worst match the stand-in's own send times (last 10 segments) within 0.1x, Longest gap the line's 1 s gaps
#     within 1 s, and Cushion the player's cushion log within 1 s
#  C12 (Bikram, 2026-12-06: "if I need 8 megabits, that I'm able to get uniformly 8 megabits") on the same panel, Stream needs shows the
#     stand-in's own rate (its segments' average size over 2 s) within 1 Mbps
#  L1-L4 (Bikram's card, 2026-12-06: "a real 30-bar chart across the column, with a line marking what the stream needs and
#     a caption explaining it"), same panel. L1 the chart has 30 bars, one a second. L2 its dashed line is at the stand-in's
#     rate within 1 Mbps. L3 its caption says "each bar = 1 s", "stream needs N Mbps" and the busiest second, each line
#     whole on screen (not cut). L4 no
#     "Last 30 s" text row is left, and no block characters are drawn (StatsPanel's debug log of every text it draws).
set -u
OUT=${OUT:-screens}
PORT=${PORT:-8097}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
mkdir -p "$OUT" "$WORK/h"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
# 300 s in 2 s segments, video held at 8 Mbps (filler keeps a still test pattern at the rate)
ffmpeg -loglevel error -f lavfi -i testsrc=size=1280x720:rate=25:duration=300 -f lavfi -i sine=frequency=440:duration=300 \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -keyint_min 50 -sc_threshold 0 \
  -b:v 8M -minrate 8M -maxrate 8M -bufsize 4M -x264-params nal-hrd=cbr -c:a aac -b:a 64k \
  -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename "$WORK/h/s%d.ts" "$WORK/h/all.m3u8"
echo "segments $(ls "$WORK/h" | grep -c '\.ts$'), average $(( $(cat "$WORK"/h/*.ts | wc -c) / $(ls "$WORK/h" | grep -c '\.ts$') / 1000 )) KB; ready in $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result-link.txt"
BASE="http://10.0.2.2:$PORT"
SERVER=
serve() { [ -n "$SERVER" ] && kill $SERVER 2>/dev/null; : > "$WORK/server.log"; python3 "$HERE/live-cushion-standin.py" "$PORT" "$WORK/server.log" "$WORK" "$1" </dev/null >/dev/null 2>&1 & SERVER=$!; sleep 1; }
trap 'kill $SERVER 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result-link.txt"; }
elog() { $A logcat -d -s MarqueeLive:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
open() {
  $A shell am force-stop $PKG
  $A shell "run-as $PKG rm -f files/live-playlist.m3u"
  $A logcat -c
  $A shell am start -n $HOME_ACT --es testLive "$BASE" --es testLiveFile "c{n}.m3u8" --es testLiveLast "'US News|c1'" --ez testLiveOpen true >/dev/null
  waitlog "cushion target .*started" 30
}

# C1 and C3: the spiky line
serve "15,15,15,2,0"
open || { res C1 0 "channel drew no picture: $(elog | tail -5 | tr '\n' ';')"; exit 1; }
sleep 15
$A logcat -c
sleep 60
L=$(elog)
echo "$L" | grep -E ' link |cushion' > "$OUT/log-link-spiky.txt"
V=$(echo "$L" | grep -o 'link [A-Za-z]*' | sort | uniq -c | tr '\n' ' ')
S=$(echo "$L" | grep -c ', stall$')
if [ -n "$V" ] && ! echo "$V" | grep -qE 'link (Slow|Buffering)' && [ "$S" = 0 ]; then res C1 1 "verdicts: $V; stalls 0"
else res C1 0 "verdicts: $V; stalls $S"; fi

# C3: open Stats (player menu, Right to the stats button, OK) and read the panel
$A shell input keyevent 20; sleep 0.8; $A shell input keyevent 20; sleep 1
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
  [ "$($A shell dumpsys activity top | grep -E 'app:id/ctl_' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'ctl_[a-z]+' | head -1)" = ctl_stats ] && break
  $A shell input keyevent 22; sleep 0.4
done
$A shell input keyevent 23; sleep 3
$A exec-out screencap -p > "$OUT/C3-stats-spiky.png"
$A logcat -d -s MarqueeLive:D | grep -E 'stats connection' | tail -1 > "$WORK/panel.txt"
$A logcat -d -s MarqueeLive:D | grep -E 'cushion target' | tail -1 > "$WORK/last.txt"
cp "$WORK/server.log" "$OUT/server-spiky.log"; cp "$WORK/panel.txt" "$OUT/panel-spiky.txt"
C3=$(python3 - "$WORK/panel.txt" "$WORK/server.log" "$WORK/last.txt" <<'PY'
import re, sys
panel = open(sys.argv[1]).read()
srv = [l.split() for l in open(sys.argv[2]) if ".ts " in l]
last = open(sys.argv[3]).read()
rows = dict(p.split(": ", 1) for p in panel.strip().split(" | ")[1:] if ": " in p)
need = ["Cushion", "Longest gap", "Delivery"]
missing = [n for n in need if rows.get(n, "null") == "null"]
cush, gap, dlv = (rows.get(n, "") for n in need)
ratios = sorted(2.0 / max(float(r[2]), 0.001) for r in srv[-10:])
med, worst = ratios[len(ratios) // 2], ratios[0]
m = re.search(r"([0-9.]+)× real time \(worst ([0-9.]+)×\)", dlv)
g = re.search(r"(\d+) s in the last", gap)
c = re.search(r"(\d+) s behind live", cush)
lc = re.search(r"behind (\d+) ms", last)
ok = bool(not missing and m and g and c and lc)
ok = ok and abs(float(m.group(1)) - med) <= 0.1 and abs(float(m.group(2)) - worst) <= 0.1 and abs(int(g.group(1)) - 1) <= 1 and abs(int(c.group(1)) - int(lc.group(1)) / 1000) <= 1
print("%d panel: Cushion '%s' | Longest gap '%s' | Delivery '%s'; missing %s; stand-in last 10 segments median %.2fx worst %.2fx, its gaps 1 s; cushion log %s ms" % (
    1 if ok else 0, cush, gap, dlv, missing, med, worst, lc.group(1) if lc else "?"))
PY
)
res C3 "${C3%% *}" "${C3#* }"
NEED=$(grep -o 'Stream needs: [^|]*' "$WORK/panel.txt" | head -1)
RATE=$(python3 -c "import os,sys; d=sys.argv[1]; f=[os.path.getsize(os.path.join(d,x)) for x in os.listdir(d) if x.endswith('.ts')]; print('%.2f' % (sum(f)/len(f)*8/2/1e6))" "$WORK/h")
if python3 -c "import re,sys; m=re.search(r'(\d+) Mbps', sys.argv[1]); sys.exit(0 if m and abs(int(m.group(1)) - float(sys.argv[2])) <= 1 else 1)" "$NEED" "$RATE"; then res C12 1 "panel '$NEED'; stand-in $RATE Mbps"
else res C12 0 "panel '${NEED:-no row}'; stand-in $RATE Mbps"; fi
CH=$($A logcat -d -s MarqueeLive:D | grep -o 'stats chart bars .*' | tail -1); echo "$CH" > "$OUT/chart-spiky.txt"
BARS=$(echo "$CH" | grep -o 'bars [0-9]*' | grep -o '[0-9]*')
CNEED=$(echo "$CH" | grep -o 'needs [0-9]* bps' | grep -o '[0-9]*')
if [ "${BARS:-0}" = 30 ]; then res L1 1 "$CH"; else res L1 0 "chart '${CH:-no chart line}'"; fi
if [ -n "$CNEED" ] && python3 -c "import sys; sys.exit(0 if abs(int(sys.argv[1])/1e6 - float(sys.argv[2])) <= 1 else 1)" "$CNEED" "$RATE"; then res L2 1 "line at $CNEED bps; stand-in $RATE Mbps"
else res L2 0 "line at '${CNEED}' bps; stand-in $RATE Mbps"; fi
# L3 also: each caption line as drawn is whole (its own log of the line's ellipsis count), so nothing is cut on screen
CUTS=$($A logcat -d -s MarqueeLive:D | grep -o "stats chart caption '.*' cut -*[0-9]*" | tail -3); echo "$CUTS" >> "$OUT/chart-spiky.txt"
if echo "$CH" | grep -q 'each bar = 1 s' && echo "$CH" | grep -q 'stream needs [0-9]* Mbps' && echo "$CH" | grep -q 'Busiest second: [0-9]* Mbps' \
  && [ "$(echo "$CUTS" | grep -c ' cut 0$')" = 3 ]; then res L3 1 "caption '${CH#*| }'; $(echo "$CUTS" | tr '\n' ';')"
else res L3 0 "caption '${CH#*| }'; $(echo "$CUTS" | tr '\n' ';')"; fi
# L4: what the Connection column draws, every text in order (StatsPanel's own debug log of its views)
DRAWN=$($A logcat -d -s MarqueeLive:D | grep -o 'stats drawn Connection: .*' | tail -1); echo "$DRAWN" > "$OUT/drawn-spiky.txt"
ROW=$(echo "$DRAWN" | tr '|' '\n' | grep -cx ' *Last 30 s *')
BLK=$(echo "$DRAWN" | grep -c '[▁▂▃▄▅▆▇█]')
if [ -z "$DRAWN" ]; then res L4 0 "no drawn line"
elif ! grep -q 'Last 30 s:' "$WORK/panel.txt" && [ "$ROW" = 0 ] && [ "$BLK" = 0 ] && echo "$DRAWN" | grep -q 'Last 30 s · each bar = 1 s'; then res L4 1 "no 'Last 30 s' row in the log or drawn; no block characters; drawn: ${DRAWN#*: }"
else res L4 0 "row in log $(grep -c 'Last 30 s:' "$WORK/panel.txt"); row drawn $ROW; block lines $BLK; drawn '${DRAWN#*: }'"; fi

# N1 (Bikram's card, 2026-12-06 "Add the note"): paused with Stats up, the buffer fills and loading stops; within 100 s
#    the chart's caption says "Nothing needed: buffer full", and has no "Busiest second" line. (L3 above is the playing
#    case: there it says "Busiest second".)
# (after the pause the player still loads until its buffer is full, about 30 s on this line; the note needs 30 s with
#  nothing coming after that, so this waits up to 100 s for it)
$A logcat -c
$A shell input keyevent 127; T1=$(date +%s)
while [ $(( $(date +%s) - T1 )) -lt 100 ]; do
  $A logcat -d -s MarqueeLive:D | grep -q 'stats chart bars .*Nothing needed' && break; sleep 2
done
NB=$($A logcat -d -s MarqueeLive:D | grep -o 'stats chart bars .*' | tail -1); echo "$NB" > "$OUT/chart-paused.txt"
NB="$NB (after $(( $(date +%s) - T1 )) s paused)"
$A exec-out screencap -p > "$OUT/N1-paused.png"
if echo "$NB" | grep -q 'Nothing needed: buffer full ([0-9]* s loaded)' && ! echo "$NB" | grep -q 'Busiest second'; then res N1 1 "(paused run) $NB"
else res N1 0 "(paused run) chart '${NB:-no chart line}'"; fi
$A shell input keyevent 126

# C2: a steady 4 Mbps line
serve "4"
open || { res C2 0 "channel drew no picture"; exit 1; }
sleep 20
$A logcat -c
sleep 20
L=$(elog)
echo "$L" | grep -E ' link |cushion' > "$OUT/log-link-steady4.txt"
LAST=$(echo "$L" | grep ' link ' | tail -1)
D=$(echo "$LAST" | grep -o 'delivery [-0-9.]*' | grep -o '[-0-9.]*$')
if echo "$LAST" | grep -q 'link Slow' && python3 -c "import sys; d=float('${D:--1}'); sys.exit(0 if 0 <= d < 1.0 else 1)"; then res C2 1 "$LAST"
else res C2 0 "${LAST:-no link line}"; fi
$A exec-out screencap -p > "$OUT/C2-steady4.png"
$A shell am force-stop $PKG
echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result-link.txt"
exit $fail
