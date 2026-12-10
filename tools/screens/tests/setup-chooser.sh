#!/usr/bin/env bash
# First run signed out: the Stremio / Nuvio chooser (criteria: /mnt/project-files/setup-chooser/criteria.md).
# Stand-ins only (tools/screens/nuvio-standin.py serves the Nuvio and Stremio sign-in codes). Under 2 minutes.
#  C1 signed out, a launch shows only MARQUEE and two tiles, Stremio left, Nuvio right
#  C2 the Stremio tile has the focus
#  C3 OK on Stremio opens "Sign in with your phone"; Back returns to the chooser
#  C4 Right, OK opens "Sign in to Nuvio" with no "Use a Stremio account"; Back returns to the chooser
#  C5 Back on the chooser closes Marquee
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-setup-chooser}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
PORT=18410
python3 -I tools/screens/nuvio-standin.py $PORT "$WORK/nuvio.log" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
DISC=http://10.0.2.2:$PORT/.well-known/nuvio
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
has() { grep -qF "text=\"$1\"" "$WORK/u.xml"; }
waittext() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do dump "${3:-}"; has "$1" && return 0; sleep 0.7; done; return 1; }
key() { $A shell input keyevent "$1"; sleep 0.8; }
texts() { python3 -I -c '
import sys, xml.etree.ElementTree as ET
print(" ".join(sorted({n.get("text") for n in ET.parse(sys.argv[1]).iter("node") if n.get("text")})))' "$WORK/u.xml"; }
focused() { python3 -I -c '
import sys, xml.etree.ElementTree as ET
print(next((n.get("content-desc") or n.get("text") for n in ET.parse(sys.argv[1]).iter("node") if n.get("focused") == "true"), ""))' "$WORK/u.xml"; }
lefts() { python3 -I -c '
import sys, re, xml.etree.ElementTree as ET
x = {n.get("text"): int(re.findall(r"\d+", n.get("bounds"))[0]) for n in ET.parse(sys.argv[1]).iter("node") if n.get("text") in ("Stremio", "Nuvio")}
print(1 if len(x) == 2 and x["Stremio"] < x["Nuvio"] else 0)' "$WORK/u.xml"; }
onchooser() { waittext "Nuvio" 6 "$1" && has "Stremio" && has "MARQUEE"; }

$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testStremio "''" --es testNuvio $DISC --ez testSignedOut true >/dev/null

# C1, C2
onchooser c1-chooser
T=$(texts)
res C1 $([ "$T" = "MARQUEE N Nuvio S Stremio" ] && [ "$(lefts)" = 1 ] && echo 1 || echo 0) "texts on screen: [$T], Stremio left of Nuvio=$(lefts)"
F=$(focused)
res C2 $([ "$F" = "Stremio" ] && echo 1 || echo 0) "focused: [$F]"

# C3
key 23
waittext "Sign in with your phone" 6 c3-stremio && s=1 || s=0
key 4
onchooser c3-back && b=1 || b=0
res C3 $([ $s = 1 ] && [ $b = 1 ] && echo 1 || echo 0) "Stremio sign-in=$s, Back to chooser=$b"

# C4
key 22; key 23
waittext "Sign in to Nuvio" 6 c4-nuvio && n=1 || n=0
grep -qF "Use a Stremio account" "$WORK/u.xml" && x=1 || x=0
key 4
onchooser c4-back && b=1 || b=0
res C4 $([ $n = 1 ] && [ $x = 0 ] && [ $b = 1 ] && echo 1 || echo 0) "Nuvio sign-in=$n, Stremio button there=$x, Back to chooser=$b"

# C5
key 4; sleep 1
TOP=$($A shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity")
echo "$TOP" | grep -q "$PKG" && q=0 || q=1
res C5 $q "top activity after Back: ${TOP##* u0 }"

exit $fail
