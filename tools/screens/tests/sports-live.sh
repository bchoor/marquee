#!/usr/bin/env bash
# Sports live rows (criteria: project file sports/criteria.md), C5-C6, under 2 minutes, stand-ins only:
# tools/screens/sports-live-standin.py is a Stremio API with SerioussportSync (UFC, F1) and Nuvio Live Sports
# (its manifest id, catalog ids and meta shape): two live games, a 24/7 network, a game in 10 minutes and one in 30 hours.
# Read from the debug log tag MarqueeSports ("rows <page>: Row=card,card | ...") and the screen.
#  C5 the Sports page opens with Live now = Lakers @ Celtics, Bills @ Chiefs (no 24/7 network), then
#     Later today = Warriors @ Suns (not the game in 30 hours), then the folders Sports = UFC, F1
#  C6 OK on the first live card lists its source (the add-on's chip, Nuvio Live Sports); picking it opens the player,
#     which fetches the stream's segments and stays up
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-sports-live}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18510}
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -f hls -hls_time 2 -hls_list_size 0 "$WORK/live.m3u8"
python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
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

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null

# --- C5: the page's rows once both add-ons have answered (the folders and the live rows load apart)
$A logcat -c; $A shell am start -n $HOME_ACT --es testStremio $API --es page sports >/dev/null
want="Live now=Lakers @ Celtics,Bills @ Chiefs | Later today=Warriors @ Suns | Sports=UFC,F1"
r=""; until=$(( $(date +%s) + 20 ))
while [ "$(date +%s)" -lt "$until" ]; do r=$(grids "$(rowsof sports)"); case "$r" in "$want"*) break;; esac; sleep 0.5; done
dump c5-hub
res C5 $(case "$r" in "$want"*) echo 1;; *) echo 0;; esac) "'$r'"

# --- C6: OK on the first live card, its source, then the player
on=""; n=0; while [ $n -lt 10 ]; do on=$(focused); [ "$on" = "Lakers @ Celtics" ] && break; sleep 0.3; n=$((n + 1)); done
key 23
src=0; n=0; while [ $n -lt 20 ]; do dump; grep -qF 'Nuvio Live Sports' "$WORK/u.xml" && { src=1; break; }; sleep 0.5; n=$((n + 1)); done
dump c6-sources
asked=$(grep -c 'GET /live/stream/tv/nuvio_sport_lal-bos' "$WORK/standin.log")
# Down onto the source card, then OK (the list opens with the remote on its filter)
played=0; top=""
for k in 20 20 20; do
    key "$k"; [ "$(focused)" = "" ] && continue
    grep -q 'focused="true"[^>]*Stand-in\|Stand-in[^>]*focused="true"' "$WORK/u.xml" && break
done
key 23
n=0; while [ $n -lt 20 ]; do top=$(front); [ "$top" = PlayerActivity ] && grep -q 'GET /media/live[0-9]*.ts' "$WORK/standin.log" && { played=1; break; }; sleep 0.5; n=$((n + 1)); done
# still the player 5 s later (a source judged dead closes it)
[ $played = 1 ] && { sleep 5; top=$(front); [ "$top" = PlayerActivity ] || played=0; }
dump c6-player
$A logcat -d > "$OUT/c6-logcat.txt" 2>/dev/null
res C6 $([ "$on" = "Lakers @ Celtics" ] && [ $src = 1 ] && [ $played = 1 ] && echo 1 || echo 0) "focus='$on' stream asked=$asked source shown=$src front='$top' segments fetched=$(grep -c 'GET /media/live[0-9]*.ts' "$WORK/standin.log")"

echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
