#!/usr/bin/env bash
# clouddl "download first" sources (Bikram, 2026-12-04): its progress in the player's place, never DOWN. The six agreed
# checks, under 2 minutes, against stand-ins only: a stand-in clouddl (clouddl-standin.py, 8790), marquee-server built from
# this tree (8098, clouddl_URL pointed at the stand-in) and a test film (8096). Debug hook testProviders=clouddl lists one
# swarmio [C2 download] release. Screen state from uiautomator and dumpsys, progress from the log (Marqueeclouddl).
#  C1 pick the DOWNLOAD FIRST card: the progress screen shows, no DOWN badge, no "source is down"
#  C2 the stand-in goes 10% -> 40%: the screen shows 40% within 5 s
#  C5 Cancel: the screen closes, clouddl still has the download
#  C4 back on Sources: the card reads DOWNLOADING 40%
#  C6 click the DOWNLOADING 40% card: the screen shows 40%
#  C3 the stand-in reaches 100%: the film starts with no key press
# The test film runs 70 s: under a minute, the player takes it for a failed-file clip of the title and calls it DOWN.
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
H=89abcdef0123456789abcdef0123456789abcdef
ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
mkdir -p "$OUT"
WORK=$(mktemp -d)
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=25:duration=70 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -movflags +faststart "$WORK/film.mp4"
(cd "$WORK" && exec python3 -m http.server 8096 >/dev/null 2>&1) &
P1=$!
python3 -I "$ROOT/tools/screens/clouddl-standin.py" 8790 http://10.0.2.2:8096/film.mp4 2>"$WORK/standin.log" &
P2=$!
(cd "$ROOT/server" && go build -o "$WORK/ms" ./cmd/marquee-server)
mkdir -p "$WORK/data"
SERVER_DATA="$WORK/data" SERVER_LISTEN=:8098 clouddl_URL=http://127.0.0.1:8790 clouddl_API_KEY=test SCRUB_ENABLED=false "$WORK/ms" >"$WORK/ms.log" 2>&1 &
P3=$!
trap 'kill $P1 $P2 $P3 2>/dev/null' EXIT
sleep 1
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
set_p() { curl -s "localhost:8790/set?hash=$H&p=$1" >/dev/null; }
top() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -oE '[A-Za-z]+Activity' | tail -1; }
key() { $A shell input keyevent "$1"; }
tblog() { $A logcat -d -s Marqueeclouddl:I | grep Marqueeclouddl; }
downlog() { $A logcat -d | grep -cE 'gave up after|dead: |source is down'; }
# every text inside the focused card, "|"-joined (empty when the focus is not on a source card)
focused() {
  $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1
  python3 -I -c '
import sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    if n.get("focused") == "true":
        print("|".join(m.get("text") for m in n.iter("node") if m.get("text"))); break
' "$WORK/u.xml"
}
# the remote's way to the clouddl card: Down until it is focused, then OK
pick() {
  for _ in 1 2 3 4 5 6; do
    f=$(focused); case "$f" in *DOWNLOAD*) echo "$f" > "$WORK/card.txt"; key 23; return 0;; esac
    key 20; sleep 0.4
  done
  return 1
}

$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testProviders clouddl --es testPick "''" --es testServer http://10.0.2.2:8098 >/dev/null; sleep 2
$A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 4

# C1: the card, then OK
set_p 10
pick; sleep 3
t=$(top); d=$(downlog); c=$(cat "$WORK/card.txt" 2>/dev/null)
$A shell screencap -p /sdcard/t1.png; $A pull /sdcard/t1.png "$OUT/c1-screen.png" >/dev/null
if [ "$t" = clouddlActivity ] && [ "$d" = 0 ]; then res C1 1 "top $t, DOWN lines $d, card '$c'"; else res C1 0 "top '$t', DOWN lines $d, card '$c'"; fi

# C2: 10% -> 40%, shown within 5 s
$A logcat -c; set_p 40; s=$(date +%s)
until tblog | grep -q 'shows 40%' || [ $(( $(date +%s) - s )) -gt 5 ]; do sleep 0.5; done
w=$(( $(date +%s) - s ))
$A shell screencap -p /sdcard/t2.png; $A pull /sdcard/t2.png "$OUT/c2-40.png" >/dev/null
if tblog | grep -q 'shows 40%'; then res C2 1 "40% on screen after ${w} s"; else res C2 0 "no 40% in ${w} s: $(tblog | tail -2 | tr '\n' ' ')"; fi

# C5: Cancel (focused) closes the screen; clouddl still lists the download
key 23; sleep 2
t=$(top); l=$(curl -s localhost:8790/v1/api/swarms/mylist | grep -c "$H")
if [ "$t" = TitleActivity ] && [ "$l" = 1 ]; then res C5 1 "top $t, clouddl still has it ($l)"; else res C5 0 "top '$t', clouddl has it: $l"; fi

# C4: the card on Sources
sleep 1; f=$(focused)
$A shell screencap -p /sdcard/t4.png; $A pull /sdcard/t4.png "$OUT/c4-card.png" >/dev/null
case "$f" in *"DOWNLOADING 40%"*) res C4 1 "card '$f'";; *) res C4 0 "card '$f'";; esac

# C6: OK on that card: the screen at 40%
$A logcat -c; key 23; sleep 3
t=$(top)
if [ "$t" = clouddlActivity ] && tblog | grep -q 'shows 40%'; then res C6 1 "top $t, $(tblog | grep -m1 -o 'shows 40%')"; else res C6 0 "top '$t': $(tblog | tail -2 | tr '\n' ' ')"; fi

# C3: 100%: the film starts by itself
$A logcat -c; set_p 100; s=$(date +%s)
until $A logcat -d | grep -q 'first frame' || [ $(( $(date +%s) - s )) -gt 15 ]; do sleep 1; done
w=$(( $(date +%s) - s )); t=$(top)
$A shell screencap -p /sdcard/t3.png; $A pull /sdcard/t3.png "$OUT/c3-playing.png" >/dev/null
if [ "$t" = PlayerActivity ] && $A logcat -d | grep -q 'first frame'; then res C3 1 "top $t, first frame after ${w} s, no key"; else res C3 0 "top '$t' after ${w} s"; fi

$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testProviders "''" --es testServer "''" >/dev/null
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
exit $fail
