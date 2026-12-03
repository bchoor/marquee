#!/usr/bin/env bash
# A cleaner Home with one My List, and a Hub page for the streaming services (criteria: marquee/home-hub/criteria.md).
# Stand-ins only: tools/screens/nuvio-standin.py (two Nuvio profiles, the stand-in keys "ann" and "bea" (from main), a Stremio API, a Jellyfin under /jf,
# a Marquee server with the "hulu" plugin, the add-on "Stand-in Streaming" with Netflix, HBO Max and Popular catalogs)
# and tools/screens/trakt-standin.py (a Trakt API). Never the live services.
#  C1    Home (Trakt signed in) has exactly Continue watching, Live TV, My List, Recently added, Recommended, Trending
#  C2    a Nuvio profile with Trakt: My List is its Nuvio list combined with its Trakt watchlist, each title once
#  C18   a title only on the Trakt watchlist (saved outside Marquee) is in that My List
#  C6    with Trakt signed in, a save goes to Nuvio and Trakt, and a removal leaves both
#  C3    the side menu has Hub and no plugin entry
#  C4    Hub shows a tile per service (Netflix, HBO Max, Hulu); OK on Netflix opens a page with only Netflix rows
#  C9    Back on that page returns to Hub with the Netflix tile focused; Back again opens the menu
#  C5    a catalog that is no service's (Popular) is on Movies; service catalogs are not
#  C7    a Nuvio profile without Trakt: My List is its Nuvio list; add and remove reach Nuvio for that profile
#  C8    the Stremio profile: My List is the Stremio library's
#  C10   Settings has no "Rows on Home" or "Browse rows on Home"
#  C20   Continue watching is the first row on Shows (shows only) and on Movies (films only), bars as on Home
#  C19   a spot kept on a Nuvio profile goes to its Nuvio progress too (Nuvio's keys); a finished one is deleted there
#  C16   Continue watching (and each bar's value) comes from the profile's own account: a Nuvio profile's Nuvio progress (a title past 90% left
#        out), the Stremio profile's Stremio library
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-home-hub}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=18400; TPORT=18410
TL="$WORK/trakt.log"; : > "$TL"
python3 -I tools/screens/nuvio-standin.py $PORT "$WORK/nuvio.log" & PS=$!
python3 -I tools/screens/trakt-standin.py trakt $TPORT "$TL" & PT=$!
trap 'kill $PS $PT 2>/dev/null; cp "$WORK"/*.log "$OUT/" 2>/dev/null' EXIT
B=http://10.0.2.2:$PORT
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeHome:I MarqueeTrakt:I MarqueeNuvio:I MarqueeSettings:I MarqueeFallback:I 2>/dev/null; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do log | grep -qF -- "$1" && return 0; sleep 0.3; done; return 1; }
# the last "page <p>:" line, without the prefix
pageline() { log | grep -F "page $1: " | tail -1 | sed "s/.*page $1: //"; }
# waits until the page's last line holds $2 (up to $3 s), then prints it
waitpage() { local until=$(( $(date +%s) + $3 )); while [ "$(date +%s)" -lt "$until" ]; do pageline "$1" | grep -qF -- "$2" && break; sleep 0.3; done; pageline "$1"; }
titles() { printf '%s' "$1" | tr '|' '\n' | sed 's/^ *//; s/:.*//' | paste -sd'|' | sed 's/|/ | /g'; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT "$@" >/dev/null; }

# the stand-ins must be listening before their test switches are set
n=0; until curl -s -o /dev/null http://127.0.0.1:$PORT/.well-known/nuvio && curl -s -o /dev/null http://127.0.0.1:$TPORT/users/settings || [ $n -ge 50 ]; do sleep 0.1; n=$((n + 1)); done
[ "$(curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/hub)" = '{"hub": true}' ] || echo "setup: the stand-in's hub data is off"
# --- setup: Nuvio by TV code (as nuvio-account.sh C1: the code shows, then the stand-in approves it), then the Stremio
# account, Jellyfin, Live TV, the server's Hulu plugin, Trakt for profile A
go --es testNuvio $B/.well-known/nuvio --es testProfile "''" --es testProfiles "''" --ez testNuvioLogin true
n=0; until grep -q "poll_tv_login_session" "$WORK/nuvio.log" || [ $n -ge 40 ]; do sleep 0.3; n=$((n + 1)); done
curl -s -X POST -d '{"on": true}' http://127.0.0.1:$PORT/test/approve >/dev/null
if ! waitlog "signed in as" 15; then
  echo "setup: no Nuvio sign-in; stand-in saw:"; tail -15 "$WORK/nuvio.log"
  $A logcat -d -s AndroidRuntime:E MarqueeNuvio:I | tail -15
  dump setup-nuvio; grep -o ' text="[^"]*"' "$WORK/u.xml" | head -15
fi
go --es testStremio $B/api --es testProfile "''" --es testJellyfin $B/jf --es testLive $B/img --es testServer $B \
   --es testPlugins hulu=Hulu --es testTrakt http://10.0.2.2:$TPORT --es testTraktId cid-test --es testTraktSecret sec-test --ez testTraktSignIn true
waitlog "signed in:" 10 || echo "setup: no Trakt sign-in"

# --- C1/C2: Home
go
h=$(waitpage home "Trending:" 15); waitpage home "Continue watching:Nuvio" 6 >/dev/null; sleep 1; h=$(pageline home)
echo "home: $h" >> "$OUT/result.txt"
# what the app and the stand-ins saw on that launch, for a reviewer when C1 fails
diag() { echo "--- diag $1"; $A logcat -d | grep -E "Marquee|AndroidRuntime|Exception" | grep -vE "MainWatch|MarqueeFocus" | tail -25; grep -E "rpc/|/addon/|/api/|/jf/" "$WORK/nuvio.log" | tail -25; }
[ "$(titles "$h")" = "Continue watching | Live TV | My List | Recently added | Recommended | Trending" ] || diag C1
t=$(titles "$h")
res C1 $([ "$t" = "Continue watching | Live TV | My List | Recently added | Recommended | Trending" ] && echo 1 || echo 0) "Home rows: $t"
cw() { printf '%s' "$1" | tr '|' '\n' | grep 'Continue watching:' | sed 's/^ *Continue watching://; s/ *$//'; }
res C16a $([ "$(cw "$h")" = "Nuvio Progress Show@25,Profile A Progress Film@50" ] && echo 1 || echo 0) "a Nuvio profile's Continue watching is its Nuvio progress, the finished film left out, bars 900000/3600000 = 25% and 2400000/4800000 = 50%: $(cw "$h")"
ml() { printf '%s' "$1" | tr '|' '\n' | grep 'My List:' | sed 's/^ *My List://; s/ *$//'; }
res C2 $([ "$(ml "$h")" = "Profile A List Film,Watchlist acct-1" ] && echo 1 || echo 0) "My List = Nuvio list + Trakt watchlist, the title on both once: $(ml "$h")"
res C18 $(ml "$h" | tr ',' '\n' | grep -qx "Watchlist acct-1" && echo 1 || echo 0) "the Trakt-only title is in My List"

# --- C3: the side menu
$A shell input keyevent 21; sleep 1; dump c3-menu
m=$(grep -o ' text="[^"]*"' "$WORK/u.xml" | sed 's/ text="//; s/"$//' | grep -v '^$' | paste -sd'|')
hub=$(printf '%s' "$m" | tr '|' '\n' | grep -qx Hub && echo 1 || echo 0)
plug=$(printf '%s' "$m" | tr '|' '\n' | grep -qx Hulu && echo 1 || echo 0)
res C3 $([ $hub = 1 ] && [ $plug = 0 ] && echo 1 || echo 0) "menu has Hub=$hub, a Hulu entry=$plug ($m)"

# --- C6: a save and a removal with Trakt signed in reach both lists
go --es testListAdd tt0068646 --es testListRemove tt0111161
waitlog "my list remove tt0111161" 6
a6=$(log | grep -o "my list \(add\|remove\) tt[0-9]* via .*" | sort | paste -sd';')
n=0; until grep -q "POST /sync/watchlist/remove " "$TL" && grep -q "POST /sync/watchlist " "$TL" || [ $n -ge 20 ]; do sleep 0.3; n=$((n + 1)); done
tw=$(grep -o "POST /sync/watchlist[a-z/]* " "$TL" | sort | uniq -c | tr -s ' ' | paste -sd';')
c6=$(curl -s -X POST -d '{}' http://127.0.0.1:$PORT/test/library | python3 -I -c 'import sys, json; print(";".join(c for c in json.load(sys.stdin)["calls"] if not c.startswith("pull")))')
res C6 $([ "$a6" = "my list add tt0068646 via nuvio+trakt: true;my list remove tt0111161 via nuvio+trakt: true" ] && printf '%s' "$tw" | grep -q "POST /sync/watchlist " && printf '%s' "$tw" | grep -q "POST /sync/watchlist/remove" \
  && printf '%s' "$c6" | grep -q "push 1 tt0068646" && printf '%s' "$c6" | grep -q "delete 1 tt0111161" && echo 1 || echo 0) "$a6; Trakt got: $tw; Nuvio got: $c6"

# --- C19: a spot kept on a Nuvio profile also goes to its Nuvio progress; a spot of 0 (finished) is deleted there
go --es testSpot tt0944947:tt0944947:2:4:1200000:3600000
waitlog "nuvio progress tt0944947" 6
go --es testSpot tt0114709:tt0114709:0:4800000
waitlog "nuvio progress tt0114709" 6
c19=$(curl -s -X POST -d '{}' http://127.0.0.1:$PORT/test/library | python3 -I -c 'import sys, json; print(";".join(c for c in json.load(sys.stdin)["calls"] if c.startswith("progress")))')
res C19 $([ "$c19" = "progress 1 tt0944947_s2e4 1200000/3600000;progress-delete 1 tt0114709" ] && echo 1 || echo 0) "Nuvio got: $c19"

# --- C4: Hub, then Netflix
go --es page hub
hb=$(waitpage hub "Your services:" 15); sleep 1; hb=$(pageline hub)
tiles=$(printf '%s' "$hb" | sed 's/^Your services://')
dump c4-hub
have=1; for s in Netflix "HBO Max" Hulu; do printf ',%s,' "$tiles" | grep -qF ",$s," || have=0; done
idx=$(printf '%s' "$tiles" | tr ',' '\n' | grep -nx Netflix | cut -d: -f1)
for _ in $(seq 2 "${idx:-1}"); do $A shell input keyevent 22; sleep 0.3; done
$A shell input keyevent 23
sp=$(waitpage service:Netflix ":" 10); sleep 1; sp=$(pageline service:Netflix)
dump c4-netflix
st=$(titles "$sp")
only=$( [ -n "$sp" ] && ! printf '%s' "$sp" | grep -qE "HBO|Popular|Hulu" && printf '%s' "$sp" | grep -q Netflix && echo 1 || echo 0)
res C4 $([ $have = 1 ] && [ $only = 1 ] && echo 1 || echo 0) "Hub tiles: $tiles; Netflix page rows: $st ($sp)"

# --- C9: Back to Hub on the Netflix tile, Back again opens the menu
$A shell input keyevent 4
waitlog "back: page=hub focus=" 4
b1=$(log | grep -o "back: page=hub focus=.*" | tail -1)
$A shell input keyevent 4
waitlog "menu open=true" 3
b2=$(log | grep -o "back: page=[a-z:A-Z]* menu open=.*" | tail -1)
res C9 $([ "$b1" = "back: page=hub focus=Netflix" ] && [ "$b2" = "back: page=hub menu open=true" ] && echo 1 || echo 0) "$b1; $b2"

# --- C5: Movies
go --es page movies
mv=$(waitpage movies "Popular" 12); waitpage movies "Continue watching:Profile" 4 >/dev/null; mv=$(pageline movies)
res C5 $(printf '%s' "$mv" | grep -q Popular && ! printf '%s' "$mv" | grep -qE "Netflix|HBO" && echo 1 || echo 0) "Movies rows: $(titles "$mv")"

# --- C20: Continue watching first on Shows and on Movies, each with only its own type, bars as on Home
mvc=$(printf '%s' "$mv" | sed 's/ |.*//')
go --es page shows
shw=$(waitpage shows "Continue watching:Nuvio" 12); sleep 1; shw=$(pageline shows); shc=$(printf '%s' "$shw" | sed 's/ |.*//')
res C20 $([ "$shc" = "Continue watching:Nuvio Progress Show@25" ] && [ "$mvc" = "Continue watching:Profile A Progress Film@50" ] && echo 1 || echo 0) "Shows' first row: $shc; Movies' first row: $mvc"

# --- C7: profile B (Nuvio, no Trakt): its Nuvio list; add and remove reach Nuvio for that profile
go --es testProfile bea
mh=$(waitpage home "My List:Profile B" 15); waitpage home "Continue watching:Profile" 5 >/dev/null; sleep 1; mh=$(pageline home)
printf '%s' "$mh" | grep -q "My List:" || { echo "profile B home: $mh"; diag C7; }
go --es testListAdd tt0068646 --es testListRemove tt0120737
waitlog "my list remove tt0120737" 6
a7=$(log | grep -o "my list \(add\|remove\) tt[0-9]* via .*" | sort | paste -sd';')
calls=$(curl -s -X POST -d '{}' http://127.0.0.1:$PORT/test/library | python3 -I -c 'import sys, json; print(";".join(c for c in json.load(sys.stdin)["calls"] if not c.startswith("pull")))')
res C7 $(printf '%s' "$mh" | grep -qF "My List:Profile B List Film" && [ "$a7" = "my list add tt0068646 via nuvio: true;my list remove tt0120737 via nuvio: true" ] \
  && printf '%s' "$calls" | grep -q "push 2 tt0068646 marquee-" && printf '%s' "$calls" | grep -q "delete 2 tt0120737" && echo 1 || echo 0) \
  "profile B's My List: $(printf '%s' "$mh" | tr '|' '\n' | grep 'My List' | sed 's/^ *//'); $a7; Nuvio got: $calls"

res C16b $([ "$(cw "$mh")" = "Profile B Progress Film@37" ] && echo 1 || echo 0) "profile B's Continue watching (Nuvio, 1800000/4800000 ms = 37%): $(cw "$mh")"

# --- C8: the Stremio profile
go --es testProfile stremio
sh=$(waitpage home "My List:Stremio" 15); waitpage home "Continue watching:Breaking" 5 >/dev/null; sleep 1; sh=$(pageline home)
res C8 $(printf '%s' "$sh" | grep -qF "My List:Stremio List Film" && echo 1 || echo 0) "Stremio's My List: $(printf '%s' "$sh" | tr '|' '\n' | grep 'My List' | sed 's/^ *//')"
res C16c $([ "$(cw "$sh")" = "Breaking Bad@20" ] && echo 1 || echo 0) "the Stremio profile's Continue watching (Stremio library, 600000/3000000 ms = 20%): $(cw "$sh")"

# --- C10: Settings
go --es testProfile "''" --es testSettings 1
waitlog "all rows:" 8
r=$(log | grep "all rows:" | tail -1 | sed 's/.*all rows: //')
echo "settings: $r" >> "$OUT/result.txt"
res C10 $([ -n "$r" ] && ! printf '%s' "$r" | grep -qE "Rows on Home|Browse rows on Home" && echo 1 || echo 0) "Settings rows without Rows on Home / Browse rows on Home"

echo "TOTAL $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
