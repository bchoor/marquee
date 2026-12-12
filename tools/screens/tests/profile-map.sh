#!/usr/bin/env bash
# Every profile of every signed-in account on Who's watching?, reported to the Marquee server for its dashboard.
# Stand-ins only (tools/screens/nuvio-standin.py: Nuvio profiles Ann, Bea, Kids plus a Stremio account with five
# profiles Dad, Mom, Teen, Little, Guest; tools/screens/trakt-standin.py server: a Marquee server's /prefs). Never the live services.
#  A Nuvio and Stremio together: Who's watching? lists the 3 Nuvio profiles and the 5 Stremio ones (8 cards)
#  B picking a Stremio profile ("Teen") loads only that profile's add-ons ("Teen add-on"), none of Nuvio's or the account's
#  C the server's household got setting/profiles with the same 8 profiles, each with its account
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-accounts}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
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
log() { $A logcat -d -s MarqueeNuvio:D MarqueeProfile:D 2>/dev/null; }
waitlog() { local n=0; while [ $n -lt $(( $2 * 5 )) ]; do log | grep -q "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
tap() { dump; python3 -I -c '
import sys, re, xml.etree.ElementTree as ET
want = sys.argv[2].lower()
for n in ET.parse(sys.argv[1]).iter("node"):
    if (n.get("text") or "").lower() == want and n.get("bounds"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)' "$WORK/u.xml" "$1" > "$WORK/xy" && $A shell input tap $(cat "$WORK/xy"); local r=$?; sleep 0.6; return $r; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }
# the start page is its own activity (Home only opens once a profile is picked)
main() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $PKG/dev.icaruslab.marquee.marquee.ProfilePickerActivity "$@" >/dev/null; }
cards() { log | grep "cards t=" | tail -1 | sed 's/.*names=//'; }


# the stand-ins take a moment to listen; a setting posted before that is lost
for _ in $(seq 1 50); do curl -s -o /dev/null http://127.0.0.1:$PORT/.well-known/nuvio && curl -s -o /dev/null http://127.0.0.1:$SPORT/test/state && break; sleep 0.2; done

# --- sign in to Nuvio by TV code (the stand-in approves it), Stremio account with five profiles
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/approve >/dev/null
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/stremio-profiles >/dev/null
go --es testNuvio $DISC --ez testNuvioLogin true
waitlog "signed in as test@example.com" 12 || true

# --- A + C: Nuvio and Stremio together, reported to a stand-in server
go --es testStremio $STREMIO --es testServer http://10.0.2.2:$SPORT --es testProfile "''" --ez testDebugLogging true
sleep 2
main
waitlog "cards t=" 14 || true
sleep 3; dump pm-who
cA=$(cards)
want="Ann/Nuvio,Bea/Nuvio,Kids/Nuvio,Dad/Stremio,Mom/Stremio,Teen/Stremio,Little/Stremio,Guest/Stremio"
res A $([ "$cA" = "$want" ] && echo 1 || echo 0) "cards: $cA"

st=$(curl -s http://127.0.0.1:$SPORT/test/state)
printf '%s' "$st" > "$OUT/pm-server.json"
got=$(printf '%s' "$st" | python3 -I -c '
import sys, json
h = (json.load(sys.stdin).get("prefs") or {}).get("", {}).get("setting/profiles")
l = json.loads(h) if isinstance(h, str) else (h or [])
print(",".join("%s/%s" % (x["name"], x["account"]) for x in l))')
res C $([ "$got" = "$want" ] && echo 1 || echo 0) "server setting/profiles: $got"

# --- B: pick Teen (the sixth card), by its name on screen
tap "Teen"; $A shell input keyevent 23
waitlog "addons stremio:" 14 && sB=$(log | grep "addons stremio:" | tail -1 | sed 's/.*addons stremio: //') || sB=none
res B $([ "$sB" = "Teen add-on" ] && echo 1 || echo 0) "Teen picked, add-ons: $sB"

echo "TOTAL $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
