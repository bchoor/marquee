#!/usr/bin/env bash
# Nuvio account sign-in beside Stremio (step 1), the agreed checks, under 2 minutes, a stand-in Nuvio only
# (tools/screens/nuvio-standin.py: profiles Bikram, Mom, Kids; Kids locked with PIN 1234; never the live Nuvio).
#  C1 TV code sign-in: the code shows, and once approved the TV is signed in with the account's profiles
#  C2 email sign-in: a wrong password is refused (app still running), the right one signs in
#  C3 the splash cards are the account's profiles, same names, count and order, each with its picture
#     (Kids has none: its letter); Kids asks for its PIN, a wrong PIN is refused, the right one opens it
#  C4 each profile gets its own add-ons in the account's order (Kids shares Bikram's; switched-off ones left out)
#  C5 signing out of Nuvio brings back the Stremio add-ons and this TV's own profiles
#  C6 a restarted app keeps the Nuvio session (token refresh, no new sign-in)
#  C7 screenshots of the sign-in screens and the splash cards (the splash before/after is profile-splash.txt)
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-nuvio}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=18400
SLOG="$WORK/nuvio.log"; : > "$SLOG"
python3 -I tools/screens/nuvio-standin.py $PORT "$SLOG" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
DISC=http://10.0.2.2:$PORT/.well-known/nuvio
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
has() { grep -qiF "$1" "$WORK/u.xml"; }
waittext() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do dump "${3:-}"; has "$1" && return 0; sleep 0.7; done; return 1; }
log() { $A logcat -d -s MarqueeNuvio:I MarqueeProfile:I 2>/dev/null; }
waitlog() { local n=0; while [ $n -lt $(( $2 * 5 )) ]; do log | grep -q "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
pref() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | grep "name=\"$1\"" | sed 's/.*">//; s/<\/string>//'; }
tap() { dump; python3 -I -c '
import sys, re, xml.etree.ElementTree as ET
want = sys.argv[2].lower(); best = None
for n in ET.parse(sys.argv[1]).iter("node"):
    t = (n.get("text") or "").lower()
    if not t or not n.get("bounds"): continue
    if t == want: best = n; break
    if want in t and best is None: best = n
if best is None: sys.exit(1)
x1, y1, x2, y2 = map(int, re.findall(r"\d+", best.get("bounds")))
print((x1 + x2) // 2, (y1 + y2) // 2)' "$WORK/u.xml" "$1" > "$WORK/xy" && $A shell input tap $(cat "$WORK/xy"); local r=$?; sleep 0.6; return $r; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }
main() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT --ez testSplash true "$@" >/dev/null; }

# --- C1: TV code sign-in (the stand-in approves once the code has shown)
go --es testNuvio $DISC --es testProfile "''" --es testProfiles "''" --ez testNuvioLogin true
waittext "WXYZ-7890" 12 c1-code && code=1 || code=0
approve() { curl -s -X POST -d "{\"on\": $1}" http://127.0.0.1:$PORT/test/approve >/dev/null; }
approve true
waitlog "signed in as test@example.com profiles=Bikram,Mom,Kids" 12 && in=1 || in=0
res C1 $([ $code = 1 ] && [ $in = 1 ] && echo 1 || echo 0) "code shown=$code, signed in with Bikram,Mom,Kids=$in ($(log | grep -m1 'signed in as' | sed 's/.*MarqueeNuvio: //'))"

# --- C3 + C4: the splash cards, pictures, PIN; Kids' add-ons are Bikram's
main
waitlog "cards t=" 12 || true
sleep 0.5; dump c3-cards
order=$(python3 -I -c '
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
cards = []
for m in re.finditer(r"<node [^>]*>", x):
    n = m.group(0); d = re.search(r"content-desc=\"([^\"]*)\"", n)
    if not d or d.group(1) not in ("Bikram", "Mom", "Kids", "Manage profiles"): continue
    b = re.search(r"bounds=\"\[(\d+),", n); cards.append((int(b.group(1)), d.group(1)))
print(",".join(c[1] for c in sorted(set(cards))))' "$WORK/u.xml")
pics=$(log | grep -o "avatar [A-Za-z]*: [a-z]*" | sort -u | tr '\n' ';')
echo "$pics" | grep -q "avatar Bikram: picture" && echo "$pics" | grep -q "avatar Mom: picture" && echo "$pics" | grep -q "avatar Kids: letter" && p=1 || p=0
res C3a $([ "$order" = "Bikram,Mom,Kids,Manage profiles" ] && [ $p = 1 ] && echo 1 || echo 0) "cards: $order; $pics"
$A shell input keyevent 22 22 23
waittext "Kids: enter PIN" 6 c3-pin && ask=1 || ask=0
$A shell input text 0000; $A shell input keyevent 66
waitlog "pin Kids: Wrong PIN" 6 && wrong=1 || wrong=0
$A shell input text 1234; $A shell input keyevent 66
waitlog "pin Kids: ok" 6 && right=1 || right=0
sleep 0.5
res C3b $([ $ask = 1 ] && [ $wrong = 1 ] && [ $right = 1 ] && [ "$(pref profile)" = kids ] && echo 1 || echo 0) "PIN asked=$ask, 0000 refused=$wrong, 1234 opened=$right, profile now '$(pref profile)'"
waitlog "addons Kids:" 12 && k=$(log | grep "addons Kids:" | tail -1 | sed 's/.*addons Kids: //') || k=none
go --es testProfile mom
waitlog "addons Mom:" 12 && m=$(log | grep "addons Mom:" | tail -1 | sed 's/.*addons Mom: //') || m=none
res C4 $([ "$k" = "Stand-in Cinemeta,Alpha" ] && [ "$m" = "Beta,Stand-in Cinemeta" ] && echo 1 || echo 0) "Kids (shares Bikram's): $k; Mom: $m"

# --- C6: restarted, the session holds by refresh alone
: > "$SLOG"
go --es testProfile "''"
waitlog "addons Bikram:" 12 && b=$(log | grep "addons Bikram:" | tail -1 | sed 's/.*addons Bikram: //') || b=none
refresh=$(grep -c "grant_type=refresh_token" "$SLOG"); again=$(grep -cE "grant_type=password|start_device_login|tv-logins-exchange" "$SLOG")
res C6 $([ "$b" = "Stand-in Cinemeta,Alpha" ] && [ "$refresh" -ge 1 ] && [ "$again" = 0 ] && echo 1 || echo 0) "after restart: add-ons $b, refreshes $refresh, new sign-ins $again"

# --- C5: sign out of Nuvio: the Stremio add-ons (the debug build's preview set) and this TV's own profiles
go --es testProfile mom --ez testNuvioSignOut true
waitlog "addons stremio:" 12 && s=$(log | grep "addons stremio:" | tail -1 | sed 's/.*addons stremio: //') || s=none
res C5 $([ "$s" != none ] && [ -z "$(pref nuvio_refresh)" ] && [ -z "$(pref profile)" ] && ! log | grep -q "addons Mom:" && echo 1 || echo 0) "signed out: Stremio add-ons back ($s), profile back to main '$(pref profile)'"

# --- C2: email sign-in, a wrong password then the right one (the TV code is never approved here)
approve false
go --es testNuvio $DISC --ez testNuvioLogin true
waittext "Use email and password" 8 c2-screen || true
$A shell input keyevent 23
waitlog "email dialog shown" 6 || true
sleep 0.5; dump c2-dialog
# the email field has the focus: type it, then the password (a tap: Down stays in the keyboard), Enter signs in
$A shell input text test@example.com; tap "Password"; $A shell input text wrong-pass; $A shell input keyevent 66
sleep 0.5; dump c2-typed
waitlog "email sign-in refused" 6 && no=1 || no=0
alive=$($A shell pidof $PKG >/dev/null && echo 1 || echo 0)
tap "wrong-pass" || true; $A shell input keyevent 123; for i in $(seq 12); do $A shell input keyevent 67; done
$A shell input text right-pass; $A shell input keyevent 66
waitlog "signed in as test@example.com" 8 && yes=1 || yes=0
log > "$OUT/c2-log.txt"; cp "$SLOG" "$OUT/c2-standin.txt"
res C2 $([ $no = 1 ] && [ $alive = 1 ] && [ $yes = 1 ] && echo 1 || echo 0) "wrong password refused=$no (app running=$alive), right password signed in=$yes"

# --- C7: screens kept for the reviewer
ls "$OUT"/*.png >/dev/null 2>&1 && res C7 1 "screens saved: $(cd "$OUT" && ls *.png | tr '\n' ' ')" || res C7 0 "no screens saved"
echo "TOTAL $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
