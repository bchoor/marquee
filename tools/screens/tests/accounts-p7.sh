#!/usr/bin/env bash
# P7 alone (re-run after a fix to P7 only; the full set is accounts.sh): Who's watching? has Manage profiles, with the
# Nuvio and Stremio account rows and the Nuvio profiles; Add profile "Test" sends Nuvio the three profiles unchanged
# plus Test, and Who's watching? then shows Test. Stand-ins only (tools/screens/nuvio-standin.py). Prints PASS/FAIL.
set -u
OUT=${OUT:-accounts-p7}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=18400; SPORT=18200
python3 -I tools/screens/nuvio-standin.py $PORT "$WORK/nuvio.log" & PS=$!
python3 -I tools/screens/trakt-standin.py server $SPORT "$WORK/server.log" & PM=$!
trap 'kill $PS $PM 2>/dev/null' EXIT
DISC=http://10.0.2.2:$PORT/.well-known/nuvio
STREMIO=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
has() { grep -qiF "$1" "$WORK/u.xml"; }
waittext() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do dump "${3:-}"; has "$1" && return 0; sleep 0.7; done; return 1; }
log() { $A logcat -d -s MarqueeNuvio:I MarqueeProfile:I 2>/dev/null; }
waitlog() { local n=0; while [ $n -lt $(( $2 * 5 )) ]; do log | grep -q "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
tap() { dump; python3 -I -c '
import sys, re, xml.etree.ElementTree as ET
want = sys.argv[2].lower()
for n in ET.parse(sys.argv[1]).iter("node"):
    if (n.get("text") or "").lower() == want and n.get("bounds"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)' "$WORK/u.xml" "$1" > "$WORK/xy" && $A shell input tap $(cat "$WORK/xy"); local r=$?; sleep 0.6; return $r; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }
main() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT --ez testSplash true "$@" >/dev/null; }
cards() { log | grep "cards t=" | tail -1 | sed 's/.*names=//'; }

# --- Nuvio sign-in by TV code (the stand-in approves it)
# the stand-ins start in the background: wait until they answer (else the approval is lost and nothing signs in)
for i in $(seq 1 30); do curl -sf -o /dev/null http://127.0.0.1:$PORT/.well-known/nuvio && break; sleep 0.1; done
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/approve >/dev/null
go --es testNuvio $DISC --ez testNuvioLogin true
waitlog "signed in as test@example.com" 12 || true

# --- P7: Manage profiles on Who's watching? (Nuvio signed in)
main
waitlog "cards t=" 12 || true
sleep 0.8; $A shell input keyevent 20; sleep 0.3; $A shell input keyevent 23
waitlog "manage rows:" 5 || true
dump p7-manage
rows7=$(log | grep "manage rows:" | tail -1 | sed 's/.*manage rows: //')
tap "Add profile"; sleep 0.5; $A shell input text Test; sleep 0.3; $A shell input keyevent 66
waitlog "pushed profiles:" 6 || true
pushed=$(curl -s -X POST -d '{}' http://127.0.0.1:$PORT/test/profiles)
kept=$(printf '%s' "$pushed" | python3 -I -c '
import sys, json
p = json.load(sys.stdin)["pushed"]
want = [(1, "Bikram", "#1E88E5"), (2, "Mom", "#E53935"), (3, "Kids", "#43A047")]
got = [(x["profile_index"], x["name"], x["avatar_color_hex"]) for x in p[:3]]
print(1 if got == want and len(p) == 4 and p[3]["name"] == "Test" else 0)')
waittext "Close" 4 || true
tap "Close"
waitlog "Test/Nuvio" 6 && t7=1 || t7=0
dump p7-who
c7=$(cards)
res P7 $([ "$rows7" = "Nuvio account · test@example.com | Stremio account · Sign in | Bikram · Nuvio profile | Mom · Nuvio profile | Kids · Nuvio profile" ] && [ $kept = 1 ] && [ $t7 = 1 ] && echo 1 || echo 0) "manage rows: $rows7; sent to Nuvio: three kept + Test=$kept; cards after: $c7"
curl -s -X POST -d '{"reset": true}' http://127.0.0.1:$PORT/test/profiles >/dev/null

echo "TOTAL $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
