#!/usr/bin/env bash
# Sports FOLLOWING as Live + Upcoming (Bikram's card 2026-12-06: "Build Live + Upcoming"), under 2 minutes, stand-ins only
# (sports-live-standin.py, PANELS=1). Supersedes Q2/Q3 of sports-following.sh, whose one-line-per-game layout he rejected.
#  G1 two followed games (one live, one upcoming): FOLLOWING=2 on top with two lines, "Live 1" and "Upcoming 1"
#  G2 on Live, panel 2 shows only the followed live game; on Upcoming, only the followed upcoming game, under a day heading
#  G3 OK on Upcoming puts the remote on that line's own game (not the first Following card)
#  G4 Unfollow from the grid, no key pressed after: panel 1 still on screen, redrawn without that game, the remote on a card or the panel
#  G5 Unfollow the last one: FOLLOWING goes, LIVE opens, panel 1 still on screen, remote not lost
#  G6 a followed upcoming game that goes live moves from Upcoming to Live; a followed game that ends drops off (panel counts)
# Freshness shortened to 5 s (debug.marquee.sportsfresh). Prints PASS/FAIL per check.
set -u
OUT=${OUT:-sports-following-groups}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18514}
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

lostfocus() { log | grep -F "focus after list change: " | tail -1 | sed 's#.*change: ##'; }
onscreen() { dump "$1"; texts; }

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null
$A shell setprop debug.marquee.sportsfresh 5
$A logcat -c; : > "$WORK/sports.log"; $A logcat -s MarqueeSports:D >> "$WORK/sports.log" 2>/dev/null & LC=$!
trap 'kill $PS $LC 2>/dev/null' EXIT
open_sports
waitpanel "v LIVE=149 | Basketball=60 | American Football=40 | Soccer=30 | Curling=19 | > UPCOMING=2 | > RERUNS=4 @ Basketball focus=true" 25 >/dev/null
# follow Lakers @ Celtics (live), then Warriors @ Suns (upcoming), as Bikram would
key 22; on1=$(focused); m1=$(follow)
key 21; key 20; key 20; key 20; key 20; key 23; sleep 0.5; key 20; key 22
on2=$(focused); m2=$(follow)

# --- G1 / G2: reopened, FOLLOWING on top with Live and Upcoming
$A shell am force-stop $PKG; : > "$WORK/sports.log"; open_sports
pg1=$(waitpanel "v FOLLOWING=2 | Live=1 | Upcoming=1 | > LIVE=149 | > UPCOMING=2 | > RERUNS=4 @ Live focus=true" 25)
rl=$(waitrows "Following · Live=Lakers @ Celtics" 5)
dump g1-live
res G1 $([ "$pg1" = "v FOLLOWING=2 | Live=1 | Upcoming=1 | > LIVE=149 | > UPCOMING=2 | > RERUNS=4 @ Live focus=true" ] && echo 1 || echo 0) "followed '$on1','$on2' ($m1/$m2); panel='$pg1'"
key 20
pu=$(waitpanel "v FOLLOWING=2 | Live=1 | Upcoming=1 | > LIVE=149 | > UPCOMING=2 | > RERUNS=4 @ Upcoming focus=true" 5)
ru=$(waitrows "Following · Today=Warriors @ Suns" 5)
dump g2-upcoming
res G2 $([ "$rl" = "Following · Live=Lakers @ Celtics" ] && [ "$ru" = "Following · Today=Warriors @ Suns" ] && echo 1 || echo 0) "Live rows='$rl' Upcoming rows='$ru'"

# --- G3: OK on Upcoming lands on its own game
key 23; sleep 0.5; on3=$(focused g3-ok)
res G3 $([ "$on3" = "Warriors @ Suns" ] && echo 1 || echo 0) "remote on '$on3' after OK on Upcoming"

# --- G4: unfollow Warriors @ Suns from the grid, then no key for 1.5 s
m4=$(follow); sleep 1.5
t4=$(onscreen g4-after-unfollow); p4=$(panel); f4=$(lostfocus); on4=$(focused)
res G4 $([ "$m4" = "Unfollow" ] && { [ "$f4" != "panel" ] || case "$p4" in *"focus=true") true;; *) false;; esac; } && echo "$t4" | grep -qx '▼  FOLLOWING' && echo "$t4" | grep -qx 'Live' && ! echo "$t4" | grep -qx 'Upcoming' && [ "$f4" != "none" ] && [ -n "$f4" ] && echo 1 || echo 0) "menu '$m4'; panel='${p4%% | > LIVE*}'; focus=$f4 on '$on4'; panel lines on screen: $(echo "$t4" | grep -E '^(▼|▶)  |^Live$|^Upcoming$' | tr '\n' ',')"

# --- G5: unfollow the last one (Lakers @ Celtics), no key after; if G4 left the remote on the panel's Live line, ▶ to its card
[ "$f4" = "panel" ] && key 22
on5=$(focused); m5=$(follow); sleep 1.5
t5=$(onscreen g5-after-last); p5=$(panel); f5=$(lostfocus)
res G5 $([ "$on5" = "Lakers @ Celtics" ] && [ "$m5" = "Unfollow" ] && ! echo "$t5" | grep -q 'FOLLOWING' && echo "$t5" | grep -qx '▼  LIVE' && [ "$f5" != "none" ] && [ -n "$f5" ] && echo 1 || echo 0) "card '$on5' menu '$m5'; panel='${p5:0:60}…'; focus=$f5"

# --- G6: from no follows (app data cleared, emulator only), follow both again; Warriors @ Suns goes live (gsw-live), then Lakers @ Celtics ends (lal-over)
$A shell pm clear $PKG >/dev/null; : > "$WORK/sports.log"; open_sports
waitpanel "v LIVE=149 | Basketball=60 | American Football=40 | Soccer=30 | Curling=19 | > UPCOMING=2 | > RERUNS=4 @ Basketball focus=true" 25 >/dev/null
key 22; follow >/dev/null
key 21; key 20; key 20; key 20; key 20; key 23; sleep 0.5; key 20; key 22; follow >/dev/null
$A shell am force-stop $PKG; : > "$WORK/sports.log"; open_sports
g6a=$(waitpanel "v FOLLOWING=2 | Live=1 | Upcoming=1 | > LIVE=149 | > UPCOMING=2 | > RERUNS=4 @ Live focus=true" 25)
touch "$WORK/gsw-live"; sleep 6; open_sports
u=$(( $(date +%s) + 10 )); g6b=""
while [ "$(date +%s)" -lt "$u" ]; do g6b=$(panel); case "$g6b" in "v FOLLOWING=2 | Live=2 | > LIVE="*) break;; esac; sleep 0.3; done
touch "$WORK/lal-over"; sleep 6; open_sports
u=$(( $(date +%s) + 10 )); g6c=""
while [ "$(date +%s)" -lt "$u" ]; do g6c=$(panel); case "$g6c" in "v FOLLOWING=1 | Live=1 | > LIVE="*) break;; esac; sleep 0.3; done
dump g6-after
res G6 $([ "$g6a" = "v FOLLOWING=2 | Live=1 | Upcoming=1 | > LIVE=149 | > UPCOMING=2 | > RERUNS=4 @ Live focus=true" ] && case "$g6b" in "v FOLLOWING=2 | Live=2 | > LIVE="*) true;; *) false;; esac && case "$g6c" in "v FOLLOWING=1 | Live=1 | > LIVE="*) true;; *) false;; esac && echo 1 || echo 0) "before='${g6a%% | > LIVE*}' went live='${g6b%% | > LIVE*}' after end='${g6c%% | > LIVE*}'"

$A shell setprop debug.marquee.sportsfresh "''"
cp "$WORK/sports.log" "$OUT/logcat-g6.txt"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
