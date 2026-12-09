#!/usr/bin/env bash
# Live TV cushion (Bikram, 2026-12-06: smooth live TV on spiky lines; /mnt/project-files/live-smooth/criteria.md).
# Stand-in only: tools/screens/live-cushion-standin.py, a live HLS channel of 2 s segments whose line can be made to
# give nothing for a while (a gap). CH=1: the playlist gives clock times (Media3's own speed control); CH=2: it doesn't
# (most IPTV playlists: Marquee's own control). Run both, on two emulators at once: CH=1 ... and CH=2 ADB_SERIAL=... PORT=8098
#  C4 a 10 s gap makes one stall and the aim grows; a second 10 s gap 30 s later plays through, with no second stall
#  C5 then 3 min of a steady line: it drifts back toward live (speed 1.01-1.03 in the log), never aims or sits over
#     60 s behind, and never jumps (no drop of more than 3 s between two 5 s log lines)
set -u
OUT=${OUT:-screens}
CH=${CH:-1}
PORT=${PORT:-8097}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
mkdir -p "$OUT" "$WORK/h"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
# 1000 s of picture and sound in 2 s segments (more than the test plays, so the channel never runs out)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=1000 -f lavfi -i sine=frequency=440:duration=1000 \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -keyint_min 50 -sc_threshold 0 -c:a aac -b:a 64k \
  -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename "$WORK/h/s%d.ts" "$WORK/h/all.m3u8"
python3 "$HERE/live-cushion-standin.py" "$PORT" "$WORK/server.log" "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
BASE="http://10.0.2.2:$PORT"
echo "ready in $(( $(date +%s) - T0 )) s"
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1 (channel $CH): $3"; else r="FAIL $1 (channel $CH): $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result-ch$CH.txt"; }
elog() { $A logcat -d -s MarqueeLive:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
gap() { echo $(( $(date +%s) + $1 )) > "$WORK/gap"; echo "gap $1 s at $(date +%T)" >> "$OUT/log-ch$CH.txt"; }
stalls() { elog | grep -c ', stall$'; }
target() { elog | grep -o 'cushion target [0-9]*' | tail -1 | grep -o '[0-9]*$'; }

$A shell am force-stop $PKG
$A shell "run-as $PKG rm -f files/live-playlist.m3u"
$A logcat -c
$A shell am start -n $HOME_ACT --es testLive "$BASE" --es testLiveFile "c{n}.m3u8" --es testLiveLast "'US News|c$CH'" --ez testLiveOpen true >/dev/null
waitlog "cushion target .*started" 20 || { res C4 0 "channel drew no picture: $(elog | tail -5 | tr '\n' ';')"; exit 1; }
sleep 15
elog | grep 'cushion kind' | tee -a "$OUT/log-ch$CH.txt"
BASE_T=$(target)

# C4
gap 10; sleep 25
S1=$(stalls); T1=$(target)
sleep 30
gap 10; sleep 25
S2=$(stalls)
if [ "$S1" = 1 ] && [ "${T1:-0}" -gt "${BASE_T:-0}" ] && [ "$S2" = 1 ]; then
  res C4 1 "aim $BASE_T ms; first gap: 1 stall, aim now $T1 ms; second gap: no new stall"
else res C4 0 "aim $BASE_T ms; after first gap: $S1 stall(s), aim $T1 ms; after second gap: $S2 stall(s)"; fi

# C5
$A logcat -c
sleep 180
L=$(elog | grep 'cushion target')
echo "$L" >> "$OUT/log-ch$CH.txt"
C5=$(echo "$L" | python3 -c '
import re, sys
rows = [tuple(m.groups()) for m in (re.search(r"target (\d+) ms, behind (\d+) ms, speed ([-0-9.]+)", l) for l in sys.stdin) if m]
t = [int(r[0]) for r in rows]; b = [int(r[1]) for r in rows]; s = [float(r[2]) for r in rows if r[2] != "-"]
if len(b) < 20: print("0 only %d log lines" % len(b)); sys.exit()
start, end = sum(b[:3]) / 3, sum(b[-3:]) / 3
fast = [x for x in s if 1.005 <= x <= 1.031]
jump = max(b[i] - b[i + 1] for i in range(len(b) - 1))
ok = end <= start - 3000 and fast and max(t + b) <= 60000 and jump <= 3000 and ", stall" not in "".join(sys.argv[1:])
print("%d behind %.1f s -> %.1f s over %d lines; %d lines at 1.005-1.031 (max speed %.3f); largest aim/behind %d ms; largest drop between lines %d ms" % (
    1 if ok else 0, start / 1000, end / 1000, len(b), len(fast), max(s) if s else 0, max(t + b), jump))
')
[ "$(echo "$L" | grep -c ', stall')" = 0 ] || C5="0 stalled during the steady line; ${C5#? }"
res C5 "${C5%% *}" "${C5#* }"
$A exec-out screencap -p > "$OUT/C5-ch$CH.png"
$A shell am force-stop $PKG
echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result-ch$CH.txt"
exit $fail
