#!/usr/bin/env bash
# Sports reruns stay fresh (the maintainer's card 2026-12-06: "Reload on open (10 min cache)"), under 2 minutes, stand-ins only.
# The 10 min is shortened to 5 s here (debug.marquee.sportsfresh); in release builds it is Sports.FRESH_MS and Api.keepFor.
# The stand-in (sports-live-standin.py, PANELS=1) adds UFC 335 once the file ufc-new exists.
#  F1 Opening Sports again within the freshness time reads nothing from SerioussportSync (no new catalog GET)
#  F2 Opening Sports after it reads SerioussportSync again and the new event shows: RERUNS 4 -> 5
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-sports-fresh}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18512}
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -f hls -hls_time 2 -hls_list_size 0 "$WORK/live.m3u8"
PANELS=1 python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
API=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeSports:D 2>/dev/null; }
rowsof() { log | grep -F "rows $1: " | tail -1 | sed "s#.*rows $1: ##"; }
key() { $A shell input keyevent "$1"; sleep 0.35; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
focused() { dump "${1:-}"; python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    if 'focused="true"' in n:
        d = re.search(r'content-desc="([^"]*)"', n)
        if d and d.group(1): print(d.group(1)); break
PY
}
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1; }
# merges a grid's later lines ("Live now 2") into its first: "Head=a,b | Head=c"
grids() { python3 -I -c '
import re, sys
out = []
for part in [p for p in sys.argv[1].split(" | ") if p]:
    t, _, cards = part.partition("=")
    m = re.match(r"^(.*) (\d+)$", t)
    if out and m and m.group(1) == out[-1][0]: out[-1][1].extend(cards.split(",")); continue
    out.append([t, cards.split(",") if cards else []])
print(" | ".join(h + "=" + ",".join(c) for h, c in out))' "$1"; }

panel() { log | grep -F "panel: " | tail -1 | sed 's#.*panel: ##'; }
# waits up to $2 s for the panel line to be $1
waitpanel() { local p="" u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do p=$(panel); [ "$p" = "$1" ] && break; sleep 0.3; done; echo "$p"; }
waitrows() { local r="" u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do r=$(grids "$(rowsof sports)"); [ "$r" = "$1" ] && break; sleep 0.3; done; echo "$r"; }
seq_names() { python3 -I -c 'import sys; print(",".join(sys.argv[1] if i == 1 and sys.argv[1] else "%s %d" % (sys.argv[2], i) for i in range(1, int(sys.argv[3]) + 1)))' "$@"; }

ufcgets() { grep -c 'GET /sss/catalog/movie/ufc-recent' "$WORK/standin.log"; }
open_sports() { $A shell am start -n $HOME_ACT --es testStremio $API --es page sports >/dev/null; }

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null
$A shell setprop debug.marquee.sportsfresh 5

$A logcat -c; open_sports
p=$(waitpanel "v LIVE=149 | Basketball=60 | American Football=40 | Soccer=30 | Curling=19 | > UPCOMING=2 | > RERUNS=4 @ Basketball focus=true" 25)
# --- F1: open again at once
g0=$(ufcgets); open_sports; sleep 2; g1=$(ufcgets)
res F1 $(case "$p" in *"RERUNS=4"*) [ "$g1" = "$g0" ] && echo 1 || echo 0;; *) echo 0;; esac) "first panel='$p' ufc catalog GETs before=$g0 after=$g1"
# --- F2: a new event in SSS, 6 s later open again
touch "$WORK/ufc-new"; sleep 6
open_sports
u=$(( $(date +%s) + 10 )); p2=""
while [ "$(date +%s)" -lt "$u" ]; do p2=$(panel); case "$p2" in *"RERUNS=5"*) break;; esac; sleep 0.3; done
g2=$(ufcgets)
dump f2-after
res F2 $(case "$p2" in *"RERUNS=5"*) [ "$g2" -gt "$g1" ] && echo 1 || echo 0;; *) echo 0;; esac) "panel='$p2' ufc catalog GETs=$g2"
$A shell setprop debug.marquee.sportsfresh "''"
$A logcat -d -s MarqueeSports:D > "$OUT/logcat.txt" 2>/dev/null

echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
