#!/usr/bin/env bash
# Nuvio account sign-in beside Stremio (step 1), the agreed checks, under 2 minutes, a stand-in Nuvio only
# (tools/screens/nuvio-standin.py: profiles Bikram, Mom, Kids; Kids locked with PIN 1234; never the live Nuvio).
#  C1 TV code sign-in: the code shows, and once approved the TV is signed in with the account's profiles
#  C2 email sign-in: a wrong password is refused (app still running), the right one signs in
#  C4 each profile gets its own add-ons in the account's order (Kids shares Bikram's; switched-off ones left out)
#  C5 signing out of Nuvio brings back the Stremio add-ons and this TV's own profiles
#  C6 a restarted app keeps the Nuvio session (token refresh, no new sign-in)
#  C7 screenshots of the sign-in screens
# Nuvio's startup and profile selection (the approved mockup):
#  D1 opened from the TV home screen: MARQUEE, "Who's watching?", "Select a profile to continue", round avatars in the
#     account's order with names (pictures; Kids its letter), a gold star and PRIMARY on Bikram, "Hold to manage profile",
#     the remote on the profile in use
#  D2 the focused avatar grows and gets its ring; the background tint follows the focused profile's colour
#  D3 Kids asks for its PIN on Nuvio's PIN screen (texts verbatim); 0000 shows "Current PIN is incorrect." and clears
#     the boxes; Back returns to the avatars; 1234 continues
#  D4 after the pick: MARQUEE and a spinner on the profile's colour until Home's first row is in; Kids' add-ons load
#  D5 the old cards and their "Manage profiles" card are gone; without a Nuvio account this TV's own profiles use
#     the same screen and holding OK opens Manage profiles
#  D6 screenshots of the three screens and of Home after them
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
log() { $A logcat -d -s MarqueeNuvio:I MarqueeProfile:I MarqueeSplash:I 2>/dev/null; }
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

# --- D1-D4 + C4: Who's watching?, the PIN, loading; Kids' add-ons are Bikram's
main
waitlog "cards t=" 12 || true
sleep 0.8; dump d1-who
who() { python3 -I -c '
import sys, re
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
cards, texts, focused = [], set(), ""
for m in re.finditer(r"<node [^>]*>", x):
    n = m.group(0)
    t = re.search(r" text=\"([^\"]*)\"", n); texts.add(t.group(1) if t else "")
    d = re.search(r"content-desc=\"([^\"]*)\"", n)
    if not d or d.group(1) not in ("Bikram", "Mom", "Kids", "Main", "Manage profiles"): continue
    b = re.search(r"bounds=\"\[(\d+),", n); cards.append((int(b.group(1)), d.group(1)))
    if "focused=\"true\"" in n: focused = d.group(1)
texts = {t.replace("&apos;", "\x27") for t in texts}
need = ["MARQUEE", "Who\x27s watching?", "Select a profile to continue", "Hold to manage profile", "PRIMARY", "★"]
miss = [w for w in need if w not in texts]
print(",".join(c[1] for c in sorted(set(cards))) + "|" + focused + "|" + ";".join(miss))' "$WORK/u.xml"; }
w=$(who); order=${w%%|*}; rest=${w#*|}; foc=${rest%%|*}; miss=${rest#*|}
pics=$(log | grep -o "avatar [A-Za-z]*: [a-z]*" | sort -u | tr '\n' ';')
echo "$pics" | grep -q "avatar Bikram: picture" && echo "$pics" | grep -q "avatar Mom: picture" && echo "$pics" | grep -q "avatar Kids: letter" && p=1 || p=0
res D1 $([ "$order" = "Bikram,Mom,Kids" ] && [ "$foc" = Bikram ] && [ -z "$miss" ] && [ $p = 1 ] && echo 1 || echo 0) "avatars: $order; remote on '$foc'; texts missing: '${miss}'; $pics"
waitlog "focus Bikram scale=1.04 ring=true tint=#1E88E5" 3 && f1=1 || f1=0
$A shell input keyevent 22
waitlog "focus Mom scale=1.04 ring=true tint=#E53935" 3 && f2=1 || f2=0
sleep 0.3; dump d2-focus-mom
res D2 $([ $f1 = 1 ] && [ $f2 = 1 ] && echo 1 || echo 0) "Bikram focused: grown+ring, tint #1E88E5=$f1; Right: Mom grown+ring, tint #E53935=$f2"
$A shell input keyevent 22 23
waittext "Enter your PIN to access Kids." 6 d3-pin && ask=1 || ask=0
t3=1; for s3 in "Use your remote or keyboard to enter 4 digits." "Forgot PIN? Reset it from your Nuvio account on nuvio website." "Press back to cancel"; do has "$s3" || t3=0; done
$A shell input keyevent 7 7 7 7
waitlog "pin Kids: Wrong PIN" 6 && wrong=1 || wrong=0
sleep 0.4; dump d3-wrong
has "Current PIN is incorrect." && red=1 || red=0
grep -q "text=\"•\"" "$WORK/u.xml" && clear=0 || clear=1
$A shell input keyevent 4
waittext "Select a profile to continue" 4 && sleep 0.4 && dump && back=$( [ "$(who | cut -d'|' -f2)" = Kids ] && echo 1 || echo 0 ) || back=0
$A shell input keyevent 23
waittext "Enter your PIN to access Kids." 4 || true
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/slow >/dev/null
$A shell input keyevent 8 9 10 11
waitlog "pin Kids: ok" 6 && right=1 || right=0
res D3 $([ $ask = 1 ] && [ $t3 = 1 ] && [ $wrong = 1 ] && [ $red = 1 ] && [ $clear = 1 ] && [ $back = 1 ] && [ $right = 1 ] && echo 1 || echo 0) "PIN screen=$ask, texts verbatim=$t3, 0000 refused=$wrong with 'Current PIN is incorrect.'=$red, boxes cleared=$clear, Back to avatars on Kids=$back, 1234 continued=$right"
waitlog "loading Kids tint=#43A047" 3 && tint=1 || tint=0
$A exec-out screencap -p > "$OUT/d4-loading.png"
curl -s -X POST -d '{"on": false}' http://127.0.0.1:$PORT/test/slow >/dev/null
log | grep -q "loading Kids .*shown=true word=MARQUEE spinner=true" && spin=1 || spin=0
waitlog "reveal t=" 12 && rev=1 || rev=0
# the gate leaves only after the loading screen showed, once Home's first row is in
lt=$(log | grep -m1 "loading Kids" | sed -n "s/.* t=\([0-9]*\).*/\1/p"); rt=$(log | grep "reveal t=" | tail -1 | sed -n "s/.*reveal t=\([0-9]*\).*/\1/p")
[ -n "$lt" ] && [ -n "$rt" ] && [ "$rt" -ge "$lt" ] || rev=0
sleep 1; dump d6-home
res D4 $([ $tint = 1 ] && [ $spin = 1 ] && [ $rev = 1 ] && [ "$(pref profile)" = kids ] && echo 1 || echo 0) "loading on Kids' green=$tint, MARQUEE+spinner=$spin, Home revealed=$rev ($(log | grep -m1 'reveal t=' | sed 's/.*MarqueeSplash: //')), profile now '$(pref profile)'"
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

# --- D5: no old cards; this TV's own profiles (no Nuvio account) on the same screen, holding OK opens Manage profiles
oldcards=$(grep -c "content-desc=\"Manage profiles\"" "$OUT/d1-who.xml")
go --es testProfiles mom --es testMainName Bikram
sleep 1; main
waitlog "cards t=" 8 || true
sleep 0.8; dump d5-local
lw=$(who); lorder=${lw%%|*}
$A shell input keyevent --longpress 23
waittext "Manage profiles" 5 d5-manage && man=1 || man=0
res D5 $([ "$oldcards" = 0 ] && [ "$lorder" = "Bikram,Mom" ] && [ $man = 1 ] && echo 1 || echo 0) "old Manage profiles card on the Nuvio screen: $oldcards; local profiles: $lorder; hold OK opened Manage profiles=$man"

# --- C2: email sign-in, a wrong password then the right one (the TV code is never approved here)
approve false
go --es testNuvio $DISC --ez testNuvioLogin true
waittext "Use email and password" 8 c2-screen || true
$A shell input keyevent 23
waitlog "email dialog shown" 6 || true
sleep 0.5; dump c2-dialog
# the email field has the focus: type it, Tab to the password (Down stays in the keyboard), Enter signs in
$A shell input text test@example.com; $A shell input keyevent 61; $A shell input text wrong-pass; $A shell input keyevent 66
sleep 0.5; dump c2-typed
waitlog "email sign-in refused" 6 && no=1 || no=0
alive=$($A shell pidof $PKG >/dev/null && echo 1 || echo 0)
$A shell input keyevent 123; for i in $(seq 12); do $A shell input keyevent 67; done
$A shell input text right-pass; $A shell input keyevent 66
waitlog "signed in as test@example.com" 8 && yes=1 || yes=0
log > "$OUT/c2-log.txt"; cp "$SLOG" "$OUT/c2-standin.txt"
res C2 $([ $no = 1 ] && [ $alive = 1 ] && [ $yes = 1 ] && echo 1 || echo 0) "wrong password refused=$no (app running=$alive), right password signed in=$yes"

# --- C7 + D6: screens kept for the reviewer
ls "$OUT"/c1-code.png "$OUT"/c2-dialog.png >/dev/null 2>&1 && res C7 1 "sign-in screens saved" || res C7 0 "sign-in screens missing"
ls "$OUT"/d1-who.png "$OUT"/d3-pin.png "$OUT"/d3-wrong.png "$OUT"/d4-loading.png "$OUT"/d6-home.png >/dev/null 2>&1 && res D6 1 "screens saved: $(cd "$OUT" && ls d*.png | tr '\n' ' ')" || res D6 0 "start screens missing"
echo "TOTAL $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
