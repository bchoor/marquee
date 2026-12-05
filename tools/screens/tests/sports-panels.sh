#!/usr/bin/env bash
# Sports two-panel page (criteria: project file sports/criteria-panels.md), P1-P7 and the source check, under 2 minutes,
# stand-ins only: tools/screens/sports-live-standin.py with PANELS=1 is a Stremio API with SerioussportSync (UFC, F1)
# and Nuvio Live Sports: 150 live events served 100 a page (Basketball 60, American Football 40, then on page 2 Soccer
# 30, Curling 19 and a 24/7 network), and upcoming Warriors @ Suns (10 min), Packers @ Bears (tomorrow), Tennis (3 days).
# Read from the debug log tag MarqueeSports ("panel: <lines> @ <line under the remote> focus=<panel has the remote>",
# "rows sports: Row=card,card | ...") and the screen.
#  P1 Sports opens with LIVE open (its sports by count, Curling included, no Networks), UPCOMING and RERUNS shut
#  P2 the sport under the remote fills panel 2 with its games only (Basketball 60, then American Football 40)
#  P3 OK on UPCOMING opens it (today and tomorrow only: no Tennis) and shuts LIVE
#  P4 OK on RERUNS lists SerioussportSync's catalogs (UFC, F1); UFC shows its events by year
#  P5 ▶ from panel 1 goes to panel 2; OK on a live game lists its source; it plays
#  P6 LIVE counts 149: both pages read (150 minus the 24/7 network), skip=100 asked
#  P7 ◀ from panel 1 opens the main side menu
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-sports-panels}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18511}
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -f hls -hls_time 2 -hls_list_size 0 "$WORK/live.m3u8"
PANELS=1 python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
API=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeSports:I 2>/dev/null; }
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

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null

# --- P1 + P6: the panel once both add-ons have answered
$A logcat -c; $A shell am start -n $HOME_ACT --es testStremio $API --es page sports >/dev/null
want1="v LIVE=149 | Basketball=60 | American Football=40 | Soccer=30 | Curling=19 | > UPCOMING=2 | > RERUNS=4 @ Basketball focus=true"
p=$(waitpanel "$want1" 25)
dump p1-panel
seen=$(python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
t = set(re.findall(r'text="([^"]*)"', x))
print(",".join(w for w in ["▼  LIVE", "Basketball", "American Football", "Soccer", "Curling", "▸  UPCOMING", "▸  RERUNS", "Networks", "Tennis"] if w in t))
PY
)
res P1 $([ "$p" = "$want1" ] && [ "$seen" = "▼  LIVE,Basketball,American Football,Soccer,Curling,▸  UPCOMING,▸  RERUNS" ] && echo 1 || echo 0) "panel='$p' on screen='$seen'"
skip=$(grep -c 'GET /live/catalog/tv/nuvio_sports_live/skip=100.json' "$WORK/standin.log")
res P6 $([ "$p" = "$want1" ] && [ "$skip" -ge 1 ] && echo 1 || echo 0) "LIVE=$(echo "$p" | sed -n 's/^v LIVE=\([0-9]*\).*/\1/p') skip=100 asked=$skip"

# --- P2: Basketball's games, then Down: American Football's
r1=$(waitrows "Basketball=$(seq_names 'Lakers @ Celtics' 'Basketball game' 60)" 5)
key 20
r2=$(waitrows "American Football=$(seq_names '' 'American Football game' 40)" 5)
p2=$(panel)
dump p2-football
res P2 $([ "$r1" = "Basketball=$(seq_names 'Lakers @ Celtics' 'Basketball game' 60)" ] && [ "$r2" = "American Football=$(seq_names '' 'American Football game' 40)" ] && echo 1 || echo 0) "basketball cards=$(echo "${r1#*=}" | tr ',' '\n' | grep -c .) football row='${r2:0:60}…' cards=$(echo "${r2#*=}" | tr ',' '\n' | grep -c .) panel @ '${p2##* @ }'"

# --- P3: Down to UPCOMING, OK
key 20; key 20; key 20
key 23
want3="> LIVE=149 | v UPCOMING=2 | American Football=1 | Basketball=1 | > RERUNS=4 @ American Football focus=true"
p=$(waitpanel "$want3" 5)
r=$(waitrows "American Football · Tomorrow=Packers @ Bears" 5)
dump p3-upcoming
res P3 $([ "$p" = "$want3" ] && [ "$r" = "American Football · Tomorrow=Packers @ Bears" ] && echo 1 || echo 0) "panel='$p' rows='$r'"

# --- P4: Down to RERUNS, OK
key 20; key 20
key 23
want4="> LIVE=149 | > UPCOMING=2 | v RERUNS=4 | UFC=2 | F1=2 @ UFC focus=true"
p=$(waitpanel "$want4" 5)
r=$(waitrows "2026=UFC 334 | 2025=UFC 322" 5)
dump p4-reruns
res P4 $([ "$p" = "$want4" ] && [ "$r" = "2026=UFC 334 | 2025=UFC 322" ] && echo 1 || echo 0) "panel='$p' rows='$r'"

# --- P7: ◀ from panel 1 opens the side menu (its names show); ▶ returns to the panel
key 21
dump p7-menu
menu=$(grep -c 'text="Settings"' "$WORK/u.xml")
key 22
back=$(waitpanel "$want4" 3)
res P7 $([ "$menu" -ge 1 ] && [ "$back" = "$want4" ] && echo 1 || echo 0) "menu names shown=$menu back on panel='${back##* @ }'"

# --- P5: Up to LIVE, OK (Basketball), ▶ to panel 2, OK on the first game, its source, the player
key 19; key 19; key 19
key 23
waitpanel "v LIVE=149 | Basketball=60 | American Football=40 | Soccer=30 | Curling=19 | > UPCOMING=2 | > RERUNS=4 @ Basketball focus=true" 5 >/dev/null
key 22
on=""; n=0; while [ $n -lt 10 ]; do on=$(focused); [ "$on" = "Lakers @ Celtics" ] && break; sleep 0.3; n=$((n + 1)); done
pf=$(panel)
key 23
src=0; n=0; while [ $n -lt 20 ]; do dump; grep -qF 'Nuvio Live Sports' "$WORK/u.xml" && { src=1; break; }; sleep 0.5; n=$((n + 1)); done
dump p5-sources
played=0; top=""
for k in 20 20 20; do
    key "$k"; [ "$(focused)" = "" ] && continue
    grep -q 'focused="true"[^>]*Stand-in\|Stand-in[^>]*focused="true"' "$WORK/u.xml" && break
done
key 23
n=0; while [ $n -lt 20 ]; do top=$(front); [ "$top" = PlayerActivity ] && grep -q 'GET /media/live[0-9]*.ts' "$WORK/standin.log" && { played=1; break; }; sleep 0.5; n=$((n + 1)); done
[ $played = 1 ] && { sleep 5; top=$(front); [ "$top" = PlayerActivity ] || played=0; }
dump p5-player
$A logcat -d > "$OUT/logcat.txt" 2>/dev/null
res P5 $([ "$on" = "Lakers @ Celtics" ] && [ "${pf##*focus=}" = false ] && [ $src = 1 ] && [ $played = 1 ] && echo 1 || echo 0) "focus='$on' panel focus=${pf##*focus=} source shown=$src front='$top' segments fetched=$(grep -c 'GET /media/live[0-9]*.ts' "$WORK/standin.log")"

echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
