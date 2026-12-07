#!/usr/bin/env bash
# Sports games played like Live TV channels (Bikram, 2026-12-07; criteria /mnt/project-files/sports/playback-criteria.md),
# stand-ins only (sports-live-standin.py, PLAYBACK=1: each game's sources behave as scripted). Prints PASS/FAIL per check.
#  S1 ◀ ◀ during a game: FOLLOWING and SPORTS playlists, one group per sport (most games first)
#  S2 no upcoming game in the panel
#  S3 sources fetched only for the game picked, followed games and the game the remote rests on (scrolling past: none)
#  S4 OK to first picture ≤ 3 s with a 0.6 s add-on; best source first (1080p before 720p)
#  S5 the add-on's 2 s answer (1 source) plays at once; asked again, 6 sources join without restarting playback
#  S6 a broken source moves to the next; a source with no picture in 8 s moves to the next
#  S7 a failed source rests (20 s here, 2 min on a TV) and a re-pick skips it; strikes grow; one that plays is cleared;
#     one stall is not a failure, 3 in a minute are
#  S8 every source fails: one pass, said once, tried again by itself (10 s here, 1 min on a TV)
#  S9 a game with no sources is dimmed "No sources yet"; OK asks the add-on again; the game playing isn't cut off
#  S10 Settings > Live TV > Sports' wait goes to the add-on (sd=2000 by default, sd=6000 when 6 s is picked)
set -u
OUT=${OUT:-sports-playback}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18520}
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=300 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -f hls -hls_time 2 -hls_list_size 0 "$WORK/live.m3u8"
PLAYBACK=1 python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
API=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { cat "$WORK/app.log" 2>/dev/null; }
calls() { grep -c "^STREAM $1 " "$WORK/standin.log" 2>/dev/null; }
key() { $A shell input keyevent "$1"; sleep "${2:-0.4}"; }
# waits up to $2 s for a log line matching $1 (grep -E) after line $3; prints it
waitlog() { local u=$(( $(date +%s) + $2 )) l=""; while [ "$(date +%s)" -lt "$u" ]; do l=$(log | tail -n +"${3:-1}" | grep -E "$1" | tail -1); [ -n "$l" ] && break; sleep 0.3; done; echo "$l"; }
mark() { log | wc -l | tr -d ' '; }
last() { log | grep -F "$1" | tail -1 | sed "s#.*$1##"; }
texts() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"
  [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }
  python3 -I -c 'import re,sys; print("\n".join(re.findall(r"text=\"([^\"]*)\"", open(sys.argv[1], encoding="utf-8", errors="ignore").read())))' "$WORK/u.xml"; }
# the remote to the group / game named $1 in the open panel (by the panel's own log), then Right (group) or nothing (game)
to_group() { for _ in $(seq 1 8); do case "$(last 'groups: ')" in *"@ $1") return 0;; esac; key 20; done; return 1; }
to_game() { for _ in $(seq 1 14); do case "$(last "list ")" in *"@ $1") return 0;; esac; key 20 0.15; done; return 1; }

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null
$A shell setprop debug.marquee.sportsrest 20
$A shell setprop debug.marquee.sportsretry 10
$A logcat -c; : > "$WORK/app.log"; $A logcat -s MarqueeSportsLive:D MarqueeSports:D >> "$WORK/app.log" 2>/dev/null & LC=$!
trap 'kill $PS $LC 2>/dev/null' EXIT

# --- S4: Lakers @ Celtics (followed), picked from Sports
$A shell am start -n $HOME_ACT --es testStremio $API --es page sports --es testFollow nuvio_sport_lal-bos --es testSportsGame nuvio_sport_lal-bos >/dev/null
fp=$(waitlog "first picture Lakers @ Celtics" 30)
t4=$(last "tune Lakers @ Celtics "); ms=$(echo "$fp" | sed -n 's/.*after \([0-9]*\) ms.*/\1/p')
res S4 $([ -n "$ms" ] && [ "$ms" -le 3000 ] && echo "$t4" | grep -q "source 1 of 2 (Feed A 1080p)" && echo 1 || echo 0) "OK to picture ${ms:-none} ms; $(log | grep -F 'sources for Lakers' | tail -1 | sed 's/.*: sources/sources/'); tuned '$t4'"

# --- S1 / S2: ◀ ◀
key 21 0.8; key 21 0.8
g1=$(last 'groups: '); t1=$(texts s1-groups)
res S1 $([ "$g1" = "> Following=1 | v Sports=18 | Soccer=12 | Basketball=3 | Ice Hockey=2 | American Football=1 @ Basketball" ] && echo "$t1" | grep -qx '▶  FOLLOWING' && echo "$t1" | grep -qx '▼  SPORTS' && echo 1 || echo 0) "groups='$g1'"
res S2 $(! log | grep -E 'groups: |list ' | grep -q 'Warriors' && ! echo "$t1" | grep -q 'Warriors' && echo 1 || echo 0) "Warriors @ Suns (upcoming) in panel logs: $(log | grep -E 'groups: |list ' | grep -c Warriors), on screen: $(echo "$t1" | grep -c Warriors)"

# --- S3: Soccer, scroll down past 11 games quickly, rest on the last
c0=$(grep -c '^STREAM' "$WORK/standin.log")
key 19 0.8; key 22 0.8                                   # Soccer, its list
$A shell input keyevent 20 20 20 20 20 20 20 20 20 20 20; sleep 2        # one call: faster than the 0.5 s rest
sc=$(grep -E '^STREAM (sc[0-9]+|ros-boc|sol-rec) ' "$WORK/standin.log" | awk '{print $2}' | sort | uniq -c | tr '\n' ' ')
l3=$(last 'list Soccer: ')
res S3 $([ "$c0" = 1 ] && [ "$(echo $sc)" = "1 sc10" ] && echo 1 || echo 0) "calls before scrolling=$c0 (picked game only); after scrolling 11 games and resting on the last: $sc; list @ ${l3##*@ }"

# --- S9: up to Sol @ Recoleta (no sources), rest, then OK
$A shell input keyevent 19 19 19 19 19 19 19 19 19 19; sleep 2
l9=$(last 'list Soccer: '); t9=$(texts s9-none)
m=$(mark); key 23 1.5
n9=$(waitlog "no sources for Sol @ Recoleta" 5 "$m"); tn=$(log | tail -n +"$m" | grep -c 'tune Sol')
res S9 $(echo "$l9" | grep -q 'Sol @ Recoleta=0' && echo "$t9" | grep -qx 'No sources yet' && [ "$(calls sol-rec)" = 2 ] && [ -n "$n9" ] && [ "$tn" = 0 ] && echo 1 || echo 0) "list='${l9:0:60}…'; dimmed on screen: $(echo "$t9" | grep -cx 'No sources yet'); calls=$(calls sol-rec) (rest + OK); tuned to it: $tn (Lakers keeps playing)"

# --- S8 + S7 strikes: Rosario @ Boca, every source broken
key 19 0.8; m=$(mark); key 23 0.5
d8=$(waitlog "no working source for Rosario @ Boca" 20 "$m")
r8=$(waitlog "retry all Rosario @ Boca" 14 "$m")
s2=$(waitlog "rest Feed P 720p.*strike 2" 12 "$m")
touch "$WORK/ros-fixed"; sleep 0.5; m2=$(mark); key 23 0.5          # OK while dead: tries again now
fx=$(waitlog "rest cleared Feed P 720p" 20 "$m2"); fp8=$(waitlog "first picture Rosario @ Boca" 15 "$m2")
res S8 $([ -n "$d8" ] && [ -n "$r8" ] && echo 1 || echo 0) "'${d8#*: }' then '${r8#*: }'"

# --- S6: Ice Hockey: Kraken (source 1 broken), Ducks (source 1 no picture)
key 21 0.8; to_group "Ice Hockey"; key 22 0.8
m=$(mark); key 23 0.5
k6=$(waitlog "first picture Kraken @ Sabres" 15 "$m"); kt=$(log | tail -n +"$m" | grep -F 'tune Kraken' | sed 's/.*source/source/' | tr '\n' ',')
key 20 0.5; m=$(mark); key 23 0.5
d6=$(waitlog "first picture Ducks @ Jets" 20 "$m"); np=$(log | tail -n +"$m" | grep -c 'no picture in 8 s')
res S6 $(echo "$k6" | grep -q "source 2" && echo "$d6" | grep -q "source 2" && [ "$np" -ge 1 ] && echo 1 || echo 0) "Kraken: $kt picture '${k6##*Sabres }'; Ducks: no-picture moves=$np, picture '${d6##*Jets }'"

# --- S7: Kraken again within its source's rest: the resting one is skipped
key 19 0.5; m=$(mark); key 23 0.5
k7=$(waitlog "tune Kraken @ Sabres" 6 "$m"); o7=$(waitlog "order Kraken @ Sabres" 6 "$m"); rx=$(log | grep -F 'rest Feed X 1080p' | head -1)
# stalls: Pistons (source 1 stalls on every segment) moves after 3; Knicks (one stall) stays
key 21 0.8; to_group "Basketball"; key 22 0.8; to_game "Pistons @ Wolves"
m=$(mark); key 23 0.5
st=$(waitlog "stall 3 in 60 s" 100 "$m"); pt=$(waitlog "tune Pistons @ Wolves source 2" 10 "$m")
to_game "Knicks @ Heat"; m=$(mark); key 23 0.5
waitlog "first picture Knicks @ Heat" 15 "$m" >/dev/null; sleep 20
ks=$(log | tail -n +"$m" | grep -c 'stall '); kn=$(log | tail -n +"$m" | grep -c 'tune Knicks')
res S7 $(echo "$k7" | grep -q "(Feed Y 720p)" && echo "$o7" | grep -q "Feed Y 720p | Feed X 1080p (resting" && echo "$rx" | grep -q "strike 1, 20 s" && [ -n "$s2" ] && [ -n "$fx" ] && [ -n "$st" ] && [ -n "$pt" ] && [ "$ks" -ge 1 ] && [ "$kn" = 1 ] && echo 1 || echo 0) \
  "re-pick in rest: order '${o7##*Sabres: }', tuned '${k7##*Sabres }'; '${rx#*: }'; Rosario P: '${s2#*: }', after fix '${fx#*: }'; Pistons: '${st#*: }' then '${pt##*Wolves }'; Knicks stalls=$ks tunes=$kn"

# --- S5: Texans @ Steelers (2 s answer with 1 source, 6 when asked again)
key 21 0.8; to_group "American Football"; key 22 0.8
m=$(mark); key 23 0.5
f5=$(waitlog "first picture Texans @ Steelers" 15 "$m")
g5=$(waitlog "fetch Texans @ Steelers \(grow 1" 15 "$m"); sleep 1
tt=$(log | tail -n +"$m" | grep -c 'tune Texans'); sd=$(grep '^STREAM tex-pit call 1 ' "$WORK/standin.log" | sed 's/.* sd \([0-9]*\).*/\1/')
res S5 $([ "$sd" = 2000 ] && echo "$g5" | grep -q "now 6" && [ "$tt" = 1 ] && [ -n "$f5" ] && echo 1 || echo 0) "first call sd=$sd; '${f5##*Steelers }'; grow: '${g5#*: }'; playback tuned $tt time(s)"

# --- S10: the 6 s setting reaches the add-on
$A shell am start -n $HOME_ACT --es testStremio $API --es page sports --ei testSportsWait 1 --es testSportsGame nuvio_sport_sc1 >/dev/null
sleep 8; s10=$(grep '^STREAM sc1 ' "$WORK/standin.log" | tail -1)
$A shell am start -n $HOME_ACT --ez testSettings true --es testSection "'Live TV'" >/dev/null; sleep 3; t10=$(texts s10-settings)
res S10 $(echo "$s10" | grep -q "sd 6000" && echo "$t10" | grep -qx "Wait for a game's first sources" && echo 1 || echo 0) "add-on asked: '${s10}'; Settings > Live TV shows the row: $(echo "$t10" | grep -cx "Wait for a game's first sources")"

$A shell setprop debug.marquee.sportsrest "''"; $A shell setprop debug.marquee.sportsretry "''"
cp "$WORK/app.log" "$OUT/logcat.txt"; cp "$WORK/standin.log" "$OUT/standin.log"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
