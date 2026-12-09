#!/usr/bin/env bash
# Sports FOLLOWING (Bikram's card 2026-12-06: "Build FOLLOWING + chevron fix"), under 2 minutes, stand-ins only
# (sports-live-standin.py, PANELS=1; files gsw-live and lal-over move Warriors @ Suns to live and end Lakers @ Celtics).
#  Q1 long OK on a live or upcoming game: "Follow game", no My List; picking it follows; on a followed game "Unfollow" removes it
#  Q2 two followed games: Sports opens with FOLLOWING=2 on top, open, listing them; panel 2 shows only them
#  Q3 a followed upcoming game that goes live shows as live in FOLLOWING; a followed game in neither list drops off
#  Q4 shut sections show "▶", the open one "▼" (no "▸")
# Freshness shortened to 5 s (debug.marquee.sportsfresh). Prints PASS/FAIL per check.
set -u
OUT=${OUT:-sports-following}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18513}
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -f hls -hls_time 2 -hls_list_size 0 "$WORK/live.m3u8"
PANELS=1 python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
API=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
# read from a live capture: logd prunes the app's older lines within seconds here (4 MiB written, 56 KiB left readable), so a later logcat -d misses them
log() { cat "$WORK/sports.log" 2>/dev/null; }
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

open_sports() { $A shell am start -n $HOME_ACT --es testStremio $API --es page sports >/dev/null; }
texts() { python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
print("\n".join(re.findall(r'text="([^"]*)"', open(sys.argv[1], encoding="utf-8", errors="ignore").read())))
PY
}
follow() {  # long OK on the focused card, then the menu's 2nd entry; prints the entry's text
    $A shell input keyevent --longpress 23; sleep 0.8; dump; local t; t=$(texts)
    echo "$t" | grep -qx 'My List' && echo "MYLIST"
    echo "$t" | grep -x 'Follow game\|Unfollow' | head -1
    key 20; key 23; sleep 0.5
}

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null
$A shell setprop debug.marquee.sportsfresh 5
$A logcat -c; : > "$WORK/sports.log"; $A logcat -s MarqueeSports:D >> "$WORK/sports.log" 2>/dev/null & LC=$!
trap 'kill $PS $LC 2>/dev/null' EXIT
open_sports
p0=$(waitpanel "v LIVE=149 | Basketball=60 | American Football=40 | Soccer=30 | Curling=19 | > UPCOMING=2 | > RERUNS=4 @ Basketball focus=true" 25)
dump q4-panel; t4=$(texts)
res Q4 $(echo "$t4" | grep -qx '▼  LIVE' && echo "$t4" | grep -qx '▶  UPCOMING' && echo "$t4" | grep -qx '▶  RERUNS' && ! echo "$t4" | grep -q '▸' && echo 1 || echo 0) "headers on screen: $(echo "$t4" | grep -E '^(▼|▶|▸)  ' | tr '\n' ',')"

# --- Q1: follow Lakers @ Celtics (live), then Warriors @ Suns (upcoming)
key 22
on1=$(focused); m1=$(follow)
key 21; key 20; key 20; key 20; key 20; key 23        # panel: Basketball -> UPCOMING, open it
sleep 0.5; key 20; key 22                              # its Basketball line, then the game
on2=$(focused); m2=$(follow)
f=$(log | grep -c 'follow .*: true')
res Q1a $([ "$on1" = "Lakers @ Celtics" ] && [ "$on2" = "Warriors @ Suns" ] && [ "$m1" = "Follow game" ] && [ "$m2" = "Follow game" ] && [ "$f" = 2 ] && echo 1 || echo 0) "cards '$on1' '$on2' menu '$m1' '$m2' follows logged=$f"

# --- Q2: reopened, FOLLOWING on top
$A shell am force-stop $PKG; : > "$WORK/sports.log"; open_sports
u=$(( $(date +%s) + 25 )); p2=""
while [ "$(date +%s)" -lt "$u" ]; do p2=$(panel); case "$p2" in "v FOLLOWING=2 | ● Lakers @ Celtics=1 | "*"Warriors @ Suns=1 | > LIVE="*"@ ● Lakers @ Celtics focus=true") break;; esac; sleep 0.3; done
r2=$(waitrows "Following=Lakers @ Celtics,Warriors @ Suns" 5)
dump q2-following
res Q2 $(case "$p2" in "v FOLLOWING=2 | ● Lakers @ Celtics=1 | "*"Warriors @ Suns=1 | > LIVE="*"@ ● Lakers @ Celtics focus=true") [ "$r2" = "Following=Lakers @ Celtics,Warriors @ Suns" ] && echo 1 || echo 0;; *) echo 0;; esac) "panel='$p2' rows='$r2'"

# --- Q3: Warriors @ Suns goes live, then Lakers @ Celtics ends
touch "$WORK/gsw-live"; sleep 6; open_sports
u=$(( $(date +%s) + 10 )); p3=""
while [ "$(date +%s)" -lt "$u" ]; do p3=$(panel); case "$p3" in *"● Warriors @ Suns=1"*) break;; esac; sleep 0.3; done
touch "$WORK/lal-over"; sleep 6; open_sports
u=$(( $(date +%s) + 10 )); p4=""
while [ "$(date +%s)" -lt "$u" ]; do p4=$(panel); case "$p4" in "v FOLLOWING=1 | ● Warriors @ Suns=1 | "*) break;; esac; sleep 0.3; done
dump q3-after
res Q3 $(case "$p3" in *"v FOLLOWING=2 | ● Lakers @ Celtics=1 | ● Warriors @ Suns=1 |"*) case "$p4" in "v FOLLOWING=1 | ● Warriors @ Suns=1 | "*) echo 1;; *) echo 0;; esac;; *) echo 0;; esac) "went live='${p3%% | > LIVE*}' after end='${p4%% | > LIVE*}'"

# --- Q1b: unfollow from the Following grid
key 22; on3=$(focused); m3=$(follow)
p5=$(waitpanel "" 0); u=$(( $(date +%s) + 5 ))
while [ "$(date +%s)" -lt "$u" ]; do p5=$(panel); case "$p5" in *FOLLOWING*) sleep 0.3;; *) break;; esac; done
res Q1b $([ "$on3" = "Warriors @ Suns" ] && [ "$m3" = "Unfollow" ] && case "$p5" in *FOLLOWING*) false;; *) true;; esac && echo 1 || echo 0) "card '$on3' menu '$m3' panel after='${p5:0:50}…'"
res Q1 $(grep -q '^PASS Q1a' "$OUT/result.txt" && grep -q '^PASS Q1b' "$OUT/result.txt" && echo 1 || echo 0) "Q1a + Q1b"

$A shell setprop debug.marquee.sportsfresh "''"
cp "$WORK/sports.log" "$OUT/logcat.txt"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
