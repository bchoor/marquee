#!/usr/bin/env bash
# Trakt in the app, per profile (marquee PR #147), capped at 80 s. Stand-ins (tools/screens/trakt-standin.py): a Trakt
# API on 18300 (the n-th device code signs in as "Account n", token tok-n) and a Marquee server on 18200.
#  T1 no Trakt app keys: Settings says to add them, and Trakt gets no request at all
#  T9 the keys set over adb (debug intent) show in Settings
#  T2 Main signs in (Account 1), Living room is not signed in, then signs in (Account 2); each keeps its own
#  T5 the launch picker shows both profiles' Trakt pictures
#  T4 Home's Trakt rows, in order, from Living room's account
#  T7 watched, watchlist and rating marks go with Living room's token only
#  T3 a 5 s play then Back on Living room: one /scrobble/stop with Living room's token, none with Main's
#  T8 resume differs by profile: Living room resumes there, Main does not
#  T6 no Trakt client ID or secret in the repository or the APK
#  S1 a new TV with only the server address gets the keys and both profiles from the server
#  S2 server down: rows, a play and its /scrobble/stop still work; keys and profiles are still there
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
TL="$WORK/trakt.log"; SL="$WORK/server.log"; : > "$TL"; : > "$SL"
# a 100 s test video of about 2.5 MB (the player treats a smaller file as a dead source)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=100 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 tools/screens/trakt-standin.py trakt 18300 "$TL" "$WORK/test.mp4" & TP=$!
python3 tools/screens/trakt-standin.py server 18200 "$SL" & SP=$!
trap 'kill $TP $SP 2>/dev/null' EXIT
fail=0
# stops before a step that would start past the approved 80 s
cap() { [ $(( $(date +%s) - T0 )) -lt 80 ] || { echo "FAIL time: 80 s used before $1" | tee -a "$OUT/result.txt"; exit 1; }; }
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeTrakt:D MarqueeProfile:D | grep -v '^-'; }
# waits up to $2 s for a log line matching $1, prints the last match
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do log | grep -q -- "$1" && { log | grep -- "$1" | tail -1; return 0; }; sleep 0.5; done; return 1; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }
launch() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT >/dev/null; }
texts() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | grep -o ' text="[^"]*"'; }
TRAKT=http://10.0.2.2:18300
sleep 1

cap T1
# --- T1: a new TV with no keys and no server
go --ez testNewTv true --es testServer "''" --es testTrakt $TRAKT --es testSettings 1
s=$(waitlog "settings:" 6); n=$(wc -l < "$TL")
case "$s" in *"Trakt app=Not set up"*) [ "$n" = 0 ] && res T1 1 "Settings says to add keys, Trakt requests: $n" || res T1 0 "Trakt requests: $n";; *) res T1 0 "'$s'";; esac

cap T9
# --- T9: keys over adb
go --es testTraktId cid-test --es testTraktSecret sec-test --es testSettings 1
s=$(waitlog "settings:" 6)
case "$s" in *"Trakt app=cid••••est"*) res T9 1 "keys set by the debug intent: ${s#*settings: }";; *) res T9 0 "'$s'";; esac

cap T2
# --- T2: each profile its own account
go --ez testTraktSignIn true; a=$(waitlog "signed in:" 8)
go --es testProfiles living-room --es testProfile living-room --es testSettings 1; b=$(waitlog "settings:" 6)
go --ez testTraktSignIn true; c=$(waitlog "signed in:" 8)
go --es testProfile "''" --es testSettings 1; d=$(waitlog "settings:" 6)
if [[ "$a" == *"Main as Account 1"* && "$b" == *"Living room's account on this TV · not signed in"* && "$c" == *"Living room as Account 2"* && "$d" == *"Main's account on this TV · Account 1"* ]]
then res T2 1 "Main = Account 1, Living room not signed in, then Account 2, Main still Account 1"; else res T2 0 "'$a' '$b' '$c' '$d'"; fi

cap T5
# --- T5: the picker's pictures (Main is on, so the picker opens on launch)
launch; sleep 3
if log | grep -q "avatar Main: picture" && log | grep -q "avatar Living room: picture"; then res T5 1 "both rows draw the Trakt picture"
else res T5 0 "$(log | grep avatar | tr '\n' ' ')"; fi
$A shell input keyevent 4

cap T4
# --- T4: Home's rows as Living room
go --es testProfile living-room
r=$(waitlog "home rows:" 15)
want="Trakt Watchlist:Watchlist acct-2 | Recommended Movies:Recommended acct-2 | Recommended Shows:Recommended show acct-2 | Trending Movies:Trending movie | Trending Shows:Trending show"
case "$r" in *"home rows: $want") res T4 1 "$want";; *) res T4 0 "'$r'";; esac

cap T7
# --- T7: marks as Living room
: > "$TL"
go --es testMark 1; sleep 3
m2=$(grep -cE '^POST /sync/(history|watchlist|ratings) tok-2' "$TL"); m1=$(grep -cE '^POST /sync/(history|watchlist|ratings) tok-1' "$TL")
[ "$m2" = 3 ] && [ "$m1" = 0 ] && res T7 1 "history, watchlist, ratings with tok-2: $m2, with tok-1: $m1" || res T7 0 "tok-2: $m2, tok-1: $m1"

cap T3
# --- T3: a 5 s play then Back, as Living room
: > "$TL"
go --es testPlay $TRAKT/test.mp4 --el testFrom 61000; sleep 6; $A shell input keyevent 4; sleep 2
s2=$(grep -c '^POST /scrobble/stop tok-2' "$TL"); s1=$(grep -c '^POST /scrobble/[a-z]* tok-1' "$TL")
[ "$s2" = 1 ] && [ "$s1" = 0 ] && res T3 1 "/scrobble/stop with tok-2: $s2, any scrobble with tok-1: $s1" || res T3 0 "stop tok-2: $s2, tok-1: $s1: $(grep scrobble "$TL" | tr '\n' ' ')"

cap T8
# --- T8: where S1 E1 resumes, by profile
go --es testProfile living-room --es testResumeAt tt0903747:1:1; lr=$(waitlog "resume " 6)
go --es testProfile "''" --es testResumeAt tt0903747:1:1; mn=$(waitlog "resume " 6)
lms=$(echo "$lr" | grep -o 'Living room tt0903747:1:1 ms=[0-9]*' | grep -o '[0-9]*$'); mms=$(echo "$mn" | grep -o 'Main tt0903747:1:1 ms=[0-9]*' | grep -o '[0-9]*$')
[ "${lms:-0}" -gt 0 ] && [ "$mms" = 0 ] && res T8 1 "Living room resumes at ${lms} ms, Main at 0" || res T8 0 "'$lr' '$mn'"

cap T6
# --- T6: nothing secret shipped (a Trakt client ID or secret is 64 hex characters)
inrepo=$(git grep -nIiE 'trakt.{0,80}[0-9a-f]{64}' -- . ':!*.lock' | wc -l)
inapk=$(unzip -p "$APK" 'classes*.dex' 2>/dev/null | strings | grep -cE '(^|[^0-9a-f])[0-9a-f]{64}([^0-9a-f]|$)')
[ "$inrepo" = 0 ] && [ "$inapk" = 0 ] && res T6 1 "repository: $inrepo, APK strings: $inapk" || res T6 0 "repository: $inrepo, APK strings: $inapk"

cap S1
# --- S1: TV A passes keys and profiles to the server; a new TV with only the server address gets them
go --es testServer http://10.0.2.2:18200 --es testTraktId cid-test --es testTraktSecret sec-test; sleep 2
go --ez testNewTv true
launch
t=""; until=$(( $(date +%s) + 8 )); while [ "$(date +%s)" -lt "$until" ]; do t=$(texts); [[ "$t" == *"Who's watching?"* ]] && break; sleep 0.5; done
$A shell input keyevent 4
go --es testSettings 1; s=$(waitlog "settings:" 6)
if [[ "$t" == *'text="Main"'* && "$t" == *'text="Living room"'* && "$s" == *"Trakt app=cid••••est"* ]]; then res S1 1 "picker lists Main and Living room; ${s#*settings: }"
else res S1 0 "picker: $(echo "$t" | tr '\n' ' ') settings: '$s'"; fi

cap S2
# --- S2: the server down
kill $SP 2>/dev/null; : > "$TL"
go --es testProfile living-room --ez testTraktSignIn true; si=$(waitlog "signed in:" 8)
go; r=$(waitlog "home rows:" 15)
go --es testPlay $TRAKT/test.mp4 --el testFrom 61000; sleep 6; $A shell input keyevent 4; sleep 2
st=$(grep -c '^POST /scrobble/stop tok-3' "$TL")
go --es testSettings 1; s=$(waitlog "settings:" 6)
if [[ "$si" == *"Account 3"* && "$r" == *"Trakt Watchlist:Watchlist acct-3"*"Trending Shows"* && "$st" = 1 && "$s" == *"Trakt app=cid••••est"* && "$s" == *"profiles=Main,Living room"* ]]
then res S2 1 "rows, one /scrobble/stop, keys and profiles with no server"; else res S2 0 "'$si' '$r' stops=$st '$s'"; fi

echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
