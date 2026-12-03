#!/usr/bin/env bash
# Profiles come only from accounts (no profiles kept on the TV); Who's watching? on every launch with Manage profiles.
# The agreed checks, under 2 minutes, stand-ins only
# (tools/screens/nuvio-standin.py: Nuvio profiles Bikram, Mom, Kids, Kids PIN 1234, plus a stand-in Stremio API with
# the add-on Gamma; tools/screens/trakt-standin.py server: a Marquee server's /household). Never the live services.
#  P1 signed out, a launch opens "Sign in to Nuvio" with "Use a Stremio account", which opens the Stremio sign-in
#  P2 Nuvio only: Who's watching? shows exactly Bikram, Mom, Kids (pictures; Kids locked), no "Hold to manage profile",
#     holding OK opens nothing
#  P3 Nuvio and Stremio: the Nuvio profiles plus one Stremio card, each with its account under the name; Stremio loads
#     the Stremio account's add-ons (Gamma), a Nuvio profile its own
#  P4 Stremio only: Who's watching? shows one card, Stremio; picking it loads the Stremio add-ons (Gamma)
#  P5 a profile left on the TV from before ("guest") shows nowhere; Settings has no Profiles row (Nuvio account first);
#     the side menu's Who's watching? opens
#  P7 Who's watching? has Manage profiles: the Nuvio and Stremio account rows and the Nuvio profiles; Add profile "Test"
#     sends Nuvio the three profiles unchanged plus Test, and Who's watching? then shows Test
#  P6 the household sent to a Marquee server carries no profiles and no main name
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-accounts}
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

# --- P1: signed out of both accounts, the launch's sign-in screen
go --es testStremio "''" --es testNuvio $DISC --es testProfiles guest --ez testSignedOut true
waittext "Use a Stremio account" 8 p1-nuvio && has "Sign in to Nuvio" && n1=1 || n1=0
tap "Use a Stremio account"
waittext "Sign in with your phone" 6 p1-stremio && s1=1 || s1=0
res P1 $([ $n1 = 1 ] && [ $s1 = 1 ] && echo 1 || echo 0) "Nuvio sign-in first with 'Use a Stremio account'=$n1, it opens the Stremio sign-in=$s1"

# --- Nuvio sign-in by TV code (the stand-in approves it)
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/approve >/dev/null
go --es testNuvio $DISC --ez testNuvioLogin true
waitlog "signed in as test@example.com" 12 || true

# --- P2 + P5 (left-over guest): Nuvio only
main
waitlog "cards t=" 12 || true
sleep 0.8; dump p2-who
c2=$(cards); pics=$(log | grep -o "avatar [A-Za-z]*: [a-z]*" | sort -u | tr '\n' ';')
nohint=$(has "Hold to manage profile" && echo 0 || echo 1)
$A shell input keyevent 22 22 23
waittext "Enter your PIN to access Kids." 5 p2-pin && lock=1 || lock=0
$A shell input keyevent 4
waittext "Select a profile to continue" 4 || true
# holding OK on Kids: no manager, and not taken as OK (that would open Kids' PIN screen)
$A shell input keyevent --longpress 23; sleep 1; dump p2-hold
held=$( log | grep -q "manage rows:" || has "Rename" || has "Enter your PIN" && echo 0 || echo 1 )
echo "$pics" | grep -q "avatar Bikram: picture" && echo "$pics" | grep -q "avatar Kids: letter" && p=1 || p=0
res P2 $([ "$c2" = "Bikram/Nuvio,Mom/Nuvio,Kids/Nuvio" ] && [ $nohint = 1 ] && [ $held = 1 ] && [ $lock = 1 ] && [ $p = 1 ] && echo 1 || echo 0) "cards: $c2; no hold hint=$nohint; hold OK opened nothing=$held; Kids asks its PIN=$lock; $pics"
guest2=$(echo "$c2" | grep -qi guest && echo 1 || echo 0)

# --- P5: the side menu's Who's watching? (Nuvio signed in) and Settings
go --es testProfile mom
waitlog "addons Mom:" 12 || true
sleep 1; $A shell input keyevent 21; sleep 1; $A shell input keyevent 19 19 19 19 19 19; sleep 0.4; $A shell input keyevent 23
waittext "Who's watching?" 5 p5-menu-picker && menu=1 || menu=0
guest5=$(has "guest" && echo 1 || echo 0)
go --ez testSettings true
waitlog "account rows:" 8 || true
rowsline=$(log | grep "account rows:" | tail -1 | sed 's/.*account rows: //')
case "$rowsline" in "Nuvio account | Stremio account | "*) first=1 ;; *) first=0 ;; esac
echo "$rowsline" | grep -q "Profiles" && prow=1 || prow=0
res P5 $([ $menu = 1 ] && [ $guest2 = 0 ] && [ $guest5 = 0 ] && [ $first = 1 ] && [ $prow = 0 ] && echo 1 || echo 0) "menu picker opened=$menu; left-over guest on the gate=$guest2, in the menu=$guest5; Settings rows: $rowsline"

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

# --- P3: Nuvio and Stremio together
go --es testStremio $STREMIO --es testProfile "''"
waitlog "addons Bikram:" 12 && b3=$(log | grep "addons Bikram:" | tail -1 | sed 's/.*addons Bikram: //') || b3=none
main
waitlog "cards t=" 12 || true
sleep 0.8; dump p3-who
c3=$(cards)
tags=$(grep -o 'text="\(Nuvio\|Stremio\)"' "$WORK/u.xml" | sort | uniq -c | tr -s ' ' | tr '\n' ';')
$A shell input keyevent 22 22 22 23
waitlog "addons stremio:" 12 && s3=$(log | grep "addons stremio:" | tail -1 | sed 's/.*addons stremio: //') || s3=none
res P3 $([ "$c3" = "Bikram/Nuvio,Mom/Nuvio,Kids/Nuvio,Stremio/Stremio" ] && [ "$s3" = Gamma ] && [ "$b3" = "Stand-in Cinemeta,Alpha" ] && echo "$tags" | grep -q '3 text="Nuvio"' && echo "$tags" | grep -q '2 text="Stremio"' && echo 1 || echo 0) "cards: $c3; account labels: $tags; Stremio picked: $s3; Bikram: $b3"

# --- P4: Stremio only
go --es testNuvio $DISC
waitlog "addons stremio:" 12 && s4=$(log | grep "addons stremio:" | tail -1 | sed 's/.*addons stremio: //') || s4=none
main
waitlog "cards t=" 12 || true
sleep 0.8; dump p4-who
c4=$(cards)
$A shell input keyevent 23
waitlog "addons stremio:" 12 && p4=$(log | grep "addons stremio:" | tail -1 | sed 's/.*addons stremio: //') || p4=none
res P4 $([ "$c4" = "Stremio/Stremio" ] && [ "$p4" = Gamma ] && echo 1 || echo 0) "cards: $c4; Stremio picked: $p4"

# --- P6: the household a Marquee server gets
go --ez testNewTv true --es testServer http://10.0.2.2:$SPORT --es testTraktId cid-test --es testTraktSecret sec-test --es testProfiles guest
sleep 2
# a launch from the TV home screen reads the server's household; it has none, so this TV sends its own
main
sleep 5
h=$(curl -s http://127.0.0.1:$SPORT/test/state)
printf '%s' "$h" > "$OUT/p6-household.json"
k=$(printf '%s' "$h" | python3 -I -c 'import sys, json; h = json.load(sys.stdin)["household"] or {}; print(",".join(sorted(h)))')
res P6 $([ -n "$k" ] && ! echo "$k" | grep -qE "profiles|mainName" && echo "$k" | grep -q traktClientId && echo 1 || echo 0) "household keys on the server: $k"

echo "TOTAL $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
