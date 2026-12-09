#!/usr/bin/env bash
# QR sign-in for Jellyfin and the Marquee server, both carried by the Nuvio account (tools/screens/tests/qr-signin.txt).
# Stand-ins only: tools/screens/nuvio-standin.py (Nuvio) and tools/screens/qr-standin.py (Jellyfin + Marquee server).
#  C1 Quick Connect shows the code and a QR whose text is <server>/web/#/quickconnect?code=<code>
#  C2 approved on the stand-in: the TV polls, signs in with Quick Connect, Settings shows "Signed in as home"
#  C3 Cancel stops the polling; the password sign-in still works
#  C4 the Marquee server dialog's QR opens a page on the TV: a wrong address is refused, a good one is saved, the page stops
#  C5 a Jellyfin sign-in goes to the Nuvio profile's media servers (provider jellyfin, address, token, user)
#  C6 a new TV on the same Nuvio profile is signed in to Jellyfin with no typing and loads its rows
#  C16 another profile of the account, with no Jellyfin of its own, gets the first profile's sign-in and the server address
#  C7 the Marquee server address goes to the Nuvio TV settings (Nuvio's own settings kept) and a new TV gets it
#  C8 Stremio only (no Nuvio): nothing goes to Nuvio
#  C10 screenshot of Settings > Local library (before and after runs)
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-qr}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
NP=18400; JP=18401
NLOG="$WORK/nuvio.log"; JLOG="$WORK/jf.log"; : > "$NLOG"; : > "$JLOG"
python3 -I tools/screens/nuvio-standin.py $NP "$NLOG" & P1=$!
python3 -I tools/screens/qr-standin.py $JP "$JLOG" & P2=$!
trap 'kill $P1 $P2 2>/dev/null; cp "$NLOG" "$JLOG" "$OUT/" 2>/dev/null' EXIT
NV=http://10.0.2.2:$NP; JF=http://10.0.2.2:$JP
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
has() { grep -qiF "$1" "$WORK/u.xml"; }
waittext() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do dump "${3:-}"; has "$1" && return 0; sleep 0.7; done; return 1; }
log() { $A logcat -d -s MarqueeNuvio:D MarqueeNuvioSync:D MarqueeQr:D 2>/dev/null; }
waitlog() { local n=0; while [ $n -lt $(( $2 * 5 )) ]; do log | grep -q "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
waitfile() { local n=0; while [ $n -lt $(( $3 * 5 )) ]; do grep -q "$2" "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
pref() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | grep "name=\"$1\"" | sed 's/.*">//; s/<\/string>//'; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }
main() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT "$@" >/dev/null; }
sync() { curl -s http://127.0.0.1:$NP/test/sync; }
field() { python3 -I -c 'import json,sys; d=json.loads(sys.argv[1]); print(eval(sys.argv[2], {"d": d}))' "$1" "$2" 2>/dev/null; }
locallib() { go --ez testSettings true "$@"; sleep 2.5; for _ in 1 2 3 4 5 6 7; do $A shell input keyevent DPAD_DOWN; done; sleep 1.2; }

# --- setup: this TV signs in to the stand-in Nuvio (TV code), with no Jellyfin and no Marquee server
go --es testNuvio $NV/.well-known/nuvio --es testProfile "''" --es testProfiles "''" --ez testJellyfinReset true --ez testNuvioLogin true
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$NP/test/approve >/dev/null
waitlog "signed in as test@example.com" 15 || echo "setup: Nuvio sign-in not seen"

# --- C10 (before): Settings > Local library as it is
locallib; dump c10-local-library-start

# --- C1: Quick Connect's code and QR
go --ez testSettings true --es testSection "'Local library'" --es testQuickConnect $JF
waittext "123456" 10 c1-quick-connect && code=1 || code=0
qr=$(log | grep -o 'MarqueeQr: qr .*' | tail -1 | sed 's/MarqueeQr: qr //' | tr -d '\r')
res C1 $([ $code = 1 ] && [ "$qr" = "$JF/web/#/quickconnect?code=123456" ] && echo 1 || echo 0) "code shown=$code, QR text '$qr'"

# --- C2: approved on the stand-in (as a phone would): the TV signs in by itself
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$JP/test/approve >/dev/null
waitfile "$JLOG" "POST /Users/AuthenticateWithQuickConnect" 12 && qc=1 || qc=0
sleep 1; dump c2-signed-in
tok=$(pref emby_token)
res C2 $([ $qc = 1 ] && [ "$tok" = tok-qc ] && has "Signed in as home" && echo 1 || echo 0) "Quick Connect sign-in=$qc, token=$tok, Settings says Signed in as home=$(has 'Signed in as home' && echo yes || echo no)"

# --- C5: the sign-in went to the Nuvio profile in use (the first, index 1)
waitlog "pushed jellyfin to profile 1" 6
s=$(sync)
got=$(field "$s" '[(x["provider_id"], x["address"], x["token"], x["user_name"]) for x in d["servers"]["1"]]')
res C5 $([ "$got" = "[('jellyfin', '$JF', 'tok-qc', 'home')]" ] && echo 1 || echo 0) "Nuvio profile 1 media servers: $got"

# --- C3: Cancel stops polling; then the password sign-in
curl -s -X POST -d '{"on": false}' http://127.0.0.1:$JP/test/approve >/dev/null
go --ez testSettings true --es testQuickConnect $JF
waittext "123456" 10 >/dev/null
$A shell input keyevent BACK; sleep 0.5
n1=$(grep -c "GET /QuickConnect/Connect" "$JLOG"); sleep 4; n2=$(grep -c "GET /QuickConnect/Connect" "$JLOG")
still=$(pref emby_token)
go --ez testSettings true --es testJellyfinSignIn "'$JF|home|right-pass'"
waitlog "password sign-in ok" 8 && pw=1 || pw=0
waitlog "pushed jellyfin to profile 1" 6
n=$(field "$(sync)" 'len(d["servers"]["1"])'); t=$(field "$(sync)" 'd["servers"]["1"][0]["token"]')
res C3 $([ "$n1" = "$n2" ] && [ "$still" = tok-qc ] && [ $pw = 1 ] && [ "$n" = 1 ] && [ "$t" = tok-pw ] && echo 1 || echo 0) "polls after Cancel: $((n2 - n1)), Cancel kept the sign-in=$([ "$still" = tok-qc ] && echo yes || echo no), password sign-in=$pw, Nuvio entry replaced (count $n, token $t)"

# --- C4 + C7 push: the Marquee server address typed on a phone (Nuvio's own TV settings already hold something)
curl -s -X POST -d '{"blob": {"version": 1, "features": {"kept": true}}}' http://127.0.0.1:$NP/test/sync >/dev/null
go --ez testSettings true --ez testServerPhone true
waitlog "phone page port" 8; port=$(log | grep -o 'phone page port [0-9]*' | tail -1 | grep -o '[0-9]*$')
url=$(log | grep -o 'MarqueeQr: qr http.*' | tail -1 | sed 's/MarqueeQr: qr //' | tr -d '\r')
sleep 0.8; dump c4-server-dialog
$A forward tcp:18410 tcp:${port:-1} >/dev/null 2>&1
page=$(curl -s -m 4 http://127.0.0.1:18410/)
bad=$(curl -s -m 8 --data-urlencode "value=http://10.0.2.2:9" http://127.0.0.1:18410/)
good=$(curl -s -m 8 --data-urlencode "value=$JF" http://127.0.0.1:18410/)
sleep 1.5; dump c4-after-save; gone=$(has "Or scan to type it" && echo 0 || echo 1)
after=$(curl -s -m 3 http://127.0.0.1:18410/ >/dev/null && echo open || echo closed)
$A forward --remove tcp:18410 >/dev/null 2>&1
saved=$(pref server_url)
res C4 $(case "$url" in "http://"*":$port/") ok=1;; *) ok=0;; esac; echo "$page" | grep -q "Save on the TV" && echo "$bad" | grep -q "Nothing was saved" && echo "$good" | grep -q "Saved on the TV" && [ "$saved" = "$JF" ] && [ $gone = 1 ] && [ "$after" = closed ] && [ $ok = 1 ] && echo 1 || echo 0) "QR '$url', form=$(echo "$page" | grep -c 'Save on the TV'), wrong refused=$(echo "$bad" | grep -c 'Nothing was saved'), good saved=$(echo "$good" | grep -c 'Saved on the TV') ($saved), dialog closed=$gone, page after=$after"
sleep 1
b=$(field "$(sync)" '(d["blobs"]["1"].get("marquee", {}).get("server_url"), d["blobs"]["1"].get("features"))')

# --- C6 + C7: a new TV on the same Nuvio account (this TV forgets both, then starts from the TV's home screen)
main --ez testJellyfinReset true --es testProfile "''"
waitlog "pulled profile 1" 10; line=$(log | grep -o 'pulled profile 1:.*' | tail -1)
tok=$(pref emby_token); srv=$(pref server_url)
waitfile "$JLOG" "GET /Users/user-1/Items?IncludeItemTypes=Movie.* ${tok:-none}" 12 && rows=1 || rows=0
locallib; dump c10-local-library; si=$(has "Signed in as home" && echo 1 || echo 0)
res C7 $([ "$b" = "('$JF', {'kept': True})" ] && [ "$srv" = "$JF" ] && echo 1 || echo 0) "Nuvio TV settings after the save: $b; new TV's address: $srv"
main --es testProfile kids
waitlog "pulled profile 3" 10 >/dev/null; sleep 0.5
kt=$(pref emby_token); ks=$(pref server_url)
res C6 $([ -n "$tok" ] && [ $rows = 1 ] && [ $si = 1 ] && echo 1 || echo 0) "new TV: $line; token=$tok; Jellyfin rows read with it=$rows; Settings Signed in as home=$si"
res C16 $([ -n "$kt" ] && [ "$kt" = "$tok" ] && [ "$ks" = "$JF" ] && echo 1 || echo 0) "another profile with no Jellyfin of its own: token=$kt (first profile's: $tok), server address=$ks"

# --- C8: Stremio only: a Jellyfin sign-in sends nothing to Nuvio
go --ez testNuvioSignOut true --es testProfile "''" --ez testJellyfinReset true
sleep 1; m=$(grep -c "sync_push_media_servers" "$NLOG")
go --ez testSettings true --es testJellyfinSignIn "'$JF|home|right-pass'"
waitlog "password sign-in ok" 8 && pw=1 || pw=0; sleep 2
m2=$(grep -c "sync_push_media_servers" "$NLOG")
res C8 $([ $pw = 1 ] && [ "$m" = "$m2" ] && echo 1 || echo 0) "signed in=$pw, pushes to Nuvio: $((m2 - m))"

echo "time: $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
