#!/usr/bin/env bash
# What TVs share through a Marquee server (marquee PR #147), capped at 45 s. Stand-ins (tools/screens/trakt-standin.py):
# a Trakt API on 18300 and a Marquee server on 18200 (it keeps its state across a restart). "A new TV" is the debug
# hook testNewTv: this TV forgets its keys, profiles, sign-ins, spots and DOWN marks.
#  C1 a play on Living room killed mid-way (a crash): the next launch sends one /scrobble/pause with Living room's
#     token, within 2% of the spot this TV kept
#  H1 a new TV on Living room resumes within 5 s of that spot, from the server's 5 s heartbeat
#  H2 with the server down, it resumes at Trakt's paused spot instead
#  D1 a source marked DOWN on one TV shows DOWN on a new TV (through the server)
#  D2 with the server down, a source marked DOWN shows DOWN here, and reaches the server on the next launch
#  D3 a mark the server holds from 8 days ago is not shown as DOWN
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
# hard cap: the whole script runs under timeout and is killed at 45 s; a kill counts as FAIL
if [ -z "${CAPPED:-}" ]; then
  mkdir -p "$OUT"; CAPPED=1 timeout -k 2 45s bash "$0" "$@"; r=$?
  [ "$r" = 124 ] || [ "$r" = 137 ] && { echo "FAIL time: killed at the 45 s cap" | tee -a "$OUT/result.txt"; exit 1; }
  exit $r
fi
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
TL="$WORK/trakt.log"; SL="$WORK/server.log"; : > "$TL"; : > "$SL"
# a 100 s test video of about 2.5 MB (the player treats a smaller file as a dead source)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=100 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 tools/screens/trakt-standin.py trakt 18300 "$TL" "$WORK/test.mp4" & TP=$!
server() { python3 tools/screens/trakt-standin.py server 18200 "$SL" & SP=$!; }
server
trap 'kill $TP $SP 2>/dev/null' EXIT
trap 'exit 1' TERM
fail=0
# stops before a step that could end past the approved 45 s ($2: the step's longest run, in s)
cap() { [ $(( $(date +%s) - T0 + $2 )) -le 45 ] || { echo "FAIL time: $1 could end past 45 s ($(( $(date +%s) - T0 )) s used, up to $2 s more)" | tee -a "$OUT/result.txt"; exit 1; }; }
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeTrakt:I MarqueeProvider:I | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do log | grep -q -- "$1" && { log | grep -- "$1" | tail -1; return 0; }; sleep 0.5; done; return 1; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }
launch() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT >/dev/null; }
# the title page over the running app (no force-stop: the hook's settings must stay written), once its sources are listed
title() { $A logcat -c; $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; waitlog "keys:" 5 >/dev/null; sleep 1; }
# waits up to 4 s for the stand-in server to hold a DOWN mark for $1
onserver() { local until=$(( $(date +%s) + 4 )); while [ "$(date +%s)" -lt "$until" ]; do
  [ "$(curl -s http://127.0.0.1:18200/test/state | python3 -I -c "import sys, json; d = json.load(sys.stdin)['dead']; print(1 if d.get(sys.argv[1], {}).get('dead') else 0)" "$1" 2>/dev/null)" = 1 ] && { echo 1; return; }; sleep 0.3; done; echo 0; }
# this TV's kept spot of S1 E2 for Living room: "ms durationMs"
spot() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | python3 -I -c '
import sys, re, html, json
m = re.search(r"name=\"watch_spots:living-room\">([^<]*)<", sys.stdin.read())
s = json.loads(html.unescape(m.group(1))).get("tt0903747:1:2") if m else None
print(s["ms"], s["d"]) if s else print(0, 1)'; }
cards() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1
  python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    d = n.get("content-desc", "")
    if re.match(r"^(4K|\d+p|\?) ", d): print(d + " :: " + "|".join(m.get("text") for m in n.iter("node") if m.get("text")))
' "$WORK/u.xml"; }
TRAKT=http://10.0.2.2:18300
RD=0123456789abcdef0123456789abcdef01234567/0@Real-cachesvc
# the stand-ins clouddl copy and searchsrc file, keyed as Rank.kt keys a source (file or hash, then provider)
TB=0123456789abcdef0123456789abcdef01234567/0@clouddl
EN=Film.1080p.WEB.mkv@searchsrc
sleep 0.5

cap TV 14
# --- TV A, one launch: Living room signs in (Account 1) and marks the Real-cachesvc copy DOWN (for D1), then plays S1 E2
# from 1:01 for about 10 s with no pause, then the app dies
go --ez testNewTv true --es testServer http://10.0.2.2:18200 --es testTrakt $TRAKT --es testTraktId cid-test --es testTraktSecret sec-test \
  --es testProfiles living-room --es testProfile living-room --ez testTraktSignIn true --es testProviders 2 --es testDead "$RD" \
  --es testPlay $TRAKT/test.mp4 --ei testEp 2 --el testFrom 61000
sleep 12; si=$(log | grep "signed in:" | tail -1)
$A shell am force-stop $PKG

cap C1 6
# --- C1: the next launch catches Trakt up
read ms d <<< "$(spot)"
: > "$TL"
launch
until=$(( $(date +%s) + 4 )); while [ "$(date +%s)" -lt "$until" ] && ! grep -q '^POST /scrobble/pause' "$TL"; do sleep 0.3; done
cu=$(log | grep -E 'catch-up:|sent ' | tr '\n' ' ')
$A shell am force-stop $PKG
p=$(grep '^POST /scrobble/pause tok-1' "$TL"); n=$(printf '%s' "$p" | grep -c .)
got=$(printf '%s' "$p" | grep -o 'progress=[0-9.]*' | head -1 | cut -d= -f2)
ok=$(python3 -c "print(1 if '$got' and abs(float('$got') - 100.0 * $ms / $d) <= 2 else 0)")
[ "$n" = 1 ] && [ "$ok" = 1 ] && res C1 1 "one pause with tok-1 at ${got}%, kept spot $(( ms / 1000 )) s of $(( d / 1000 )) s" || res C1 0 "pauses: $n ($p), kept $ms of $d; TV A '$si'; app: $cu; Trakt got: $(tr '\n' ' ' < "$TL")"

cap H1 6
# --- H1: a new TV resumes from the server's heartbeat
read ms d <<< "$(spot)"
go --ez testNewTv true --es testProfile living-room --es testResumeAt tt0903747:1:2; r=$(waitlog "resume " 6)
b=$(echo "$r" | grep -o 'ms=[0-9]*' | cut -d= -f2)
[ -n "$b" ] && [ "$b" -gt 0 ] && [ $(( b > ms ? b - ms : ms - b )) -le 5000 ] && res H1 1 "resumes at $(( b / 1000 )) s, TV A was at $(( ms / 1000 )) s" || res H1 0 "'$r', TV A at $ms"

cap H2 9
# --- H2: the server down, Trakt's spot
kill $SP 2>/dev/null
curl -s -XPOST http://127.0.0.1:18300/test/next-account -d '{"n":1}' >/dev/null
go --es testTraktId cid-test --es testTraktSecret sec-test --es testProfile living-room --ez testTraktSignIn true; waitlog "signed in:" 8 >/dev/null
go --es testResumeAt tt0903747:1:2; r=$(waitlog "resume " 6)
pct=$(echo "$r" | grep -o 'pct=[0-9.]*' | cut -d= -f2)
ok=$(python3 -c "print(1 if '$pct' and '$got' and abs(float('$pct') - float('$got')) <= 0.1 else 0)")
[ "$ok" = 1 ] && res H2 1 "resumes at Trakt's ${pct}%" || res H2 0 "'$r', Trakt has ${got}%"

cap D1 7
# --- D1 and D3: the Real-cachesvc copy TV A marked DOWN shows DOWN on a new TV; an 8-day-old searchsrc mark the
# server holds is not shown
server; rdon=$(onserver "$RD")
old=$(( ($(date +%s) - 8 * 86400) * 1000 ))
curl -s -XPOST http://127.0.0.1:18200/test/dead -d "{\"$EN\": {\"at\": $old, \"dead\": true}}" >/dev/null
go --ez testNewTv true --es testProviders 2 --es testPick "''"
title; c=$(cards)
[ "$(echo "$c" | grep '|RD$' | grep -c '|DOWN|')" = 1 ] && res D1 1 "Real-cachesvc card DOWN on the new TV" || res D1 0 "RD on the server: $rdon: $c"
end=$(echo "$c" | grep '|searchsrc$' | grep -c '|DOWN|')
# the planted mark must name the app's own key for that card, or "not shown" would prove nothing
haskey=$(log | grep -o 'keys: .*' | tail -1 | tr ' ' '\n' | grep -cxF "$EN")
[ "$haskey" = 1 ] && [ "$end" = 0 ] && [ "$(echo "$c" | grep -c '|searchsrc$')" = 1 ] && res D3 1 "the 8-day-old searchsrc mark is not shown" || res D3 0 "searchsrc DOWN: $end, key in the app: $haskey: $c"

cap D2 10
# --- D2: clouddl marked DOWN with the server down shows DOWN here, and reaches the server on the next launch
kill $SP 2>/dev/null
go --es testDead "$TB"
title; c=$(cards); tbd=$(echo "$c" | grep '|TB$' | grep -c '|DOWN|')
server; launch; onserver=$(onserver "$TB")
[ "$tbd" = 1 ] && [ "$onserver" = 1 ] && res D2 1 "clouddl DOWN with the server down, on the server after the next launch" || res D2 0 "DOWN here: $tbd, on the server: $onserver"

echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
