#!/usr/bin/env bash
# Side-menu avatar (Bikram: "whatever avatar is available for a given profile, we should be rendering that").
# Stand-in Nuvio only (tools/screens/nuvio-standin.py: Ann has a picture, Kids has none); never the live Nuvio.
#  C1 Nuvio profile with a picture (Ann): the menu's top avatar is that picture, not the letter ring
#  C2 profile with no picture anywhere (Kids): the menu's top avatar is still the letter ring
#  C3 the APK given as $1 is under 4,194,304 bytes
# The avatar is judged from the screen itself: the share of bright pixels inside the avatar's own bounds
# (a round picture fills about 78%; a letter ring about a third). Prints PASS/FAIL per check.
# Usage: tools/screens/tests/menu-avatar.sh <installed debug apk>
set -u
APK=${1:-}
OUT=${OUT:-menu-avatar}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=18410
SLOG="$WORK/nuvio.log"; : > "$SLOG"
python3 -I tools/screens/nuvio-standin.py $PORT "$SLOG" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
sleep 1
DISC=http://10.0.2.2:$PORT/.well-known/nuvio
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeNuvio:D 2>/dev/null; }
waitlog() { local n=0; while [ $n -lt $(( $2 * 5 )) ]; do log | grep -q "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }
# bright share inside the menu avatar of profile $1 (its menu row's content-desc), saved as $2.png/.xml
share() {
  $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml > "$WORK/u.xml" 2>/dev/null
  $A exec-out screencap > "$WORK/s.raw"; $A exec-out screencap -p > "$OUT/$2.png"; cp "$WORK/u.xml" "$OUT/$2.xml"
  python3 -I -c '
import sys, re, struct, xml.etree.ElementTree as ET
want = sys.argv[3]
box = None
for n in ET.parse(sys.argv[1]).iter("node"):
    if n.get("content-desc") == want and n.get("clickable") == "true":
        kids = [k for k in n if k.get("class", "").endswith("ImageView")]
        if kids: box = list(map(int, re.findall(r"\d+", kids[0].get("bounds")))); break
if box is None: print("none"); sys.exit(0)
raw = open(sys.argv[2], "rb").read()
w, h = struct.unpack("<II", raw[:8]); off = len(raw) - w * h * 4
x1, y1, x2, y2 = box; tot = bright = 0
for y in range(y1, y2):
    row = off + (y * w) * 4
    for x in range(x1, x2):
        r, g, b = raw[row + x * 4], raw[row + x * 4 + 1], raw[row + x * 4 + 2]
        tot += 1; bright += (0.299 * r + 0.587 * g + 0.114 * b) > 140
print("%.2f %d,%d,%d,%d" % (bright / max(tot, 1), x1, y1, x2, y2))' "$WORK/u.xml" "$WORK/s.raw" "$1"
}
# picture: share >= 0.55; letter ring: share <= 0.45; polls up to $3 s for the expected one
judge() { local until=$(( $(date +%s) + $3 )) s; while :; do s=$(share "$1" "$2"); v=${s%% *}
  if [ "$v" != none ]; then if [ "$4" = picture ]; then awk "BEGIN{exit !($v >= 0.55)}" && break; else awk "BEGIN{exit !($v <= 0.45)}" && break; fi; fi
  [ "$(date +%s)" -ge "$until" ] && break; sleep 0.7; done; echo "$s"; }

# sign in to the stand-in Nuvio by TV code
go --es testNuvio $DISC --es testProfile "''" --es testProfiles "''" --ez testNuvioLogin true
sleep 3; curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/approve >/dev/null
waitlog "signed in as test@example.com profiles=Ann,Bea,Kids" 15 && in=1 || in=0
[ $in = 1 ] || echo "note: stand-in sign-in not seen in the log"

# C1: Ann (Nuvio picture) -> the picture
go --es testProfile "''"
s=$(judge Ann c1-ann 12 picture); v=${s%% *}
res C1 $([ "$v" != none ] && awk "BEGIN{exit !($v >= 0.55)}" && echo 1 || echo 0) "Ann's menu avatar bright share=$v (picture >= 0.55) at ${s#* }"

# C2: Kids (no picture) -> the letter ring
go --es testProfile kids
sleep 4; s=$(judge Kids c2-kids 4 letter); v=${s%% *}
res C2 $([ "$v" != none ] && awk "BEGIN{exit !($v <= 0.45)}" && echo 1 || echo 0) "Kids' menu avatar bright share=$v (letter <= 0.45) at ${s#* }"

# C3: size
if [ -n "$APK" ] && [ -f "$APK" ]; then sz=$(wc -c < "$APK" | tr -d ' '); res C3 $([ "$sz" -lt 4194304 ] && echo 1 || echo 0) "$APK $sz B (< 4,194,304)"
else res C3 0 "no APK given"; fi
echo "time $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
