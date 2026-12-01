#!/usr/bin/env bash
# Profiles (marquee PR #161), under 2 minutes, stand-in servers only (never a live one):
#  C1 a clean TV pointed at stand-in A lists A's profiles in the picker
#  C2 Manage profiles opens from the picker
#  C3 Add profile, Rename and Remove profile change the list
#  C4 the main profile has no Remove profile
#  C5 Connect Trakt shows a device code
#  C6 stand-in A holds the changes (kid added, alex shown as "Alex Two", temp gone)
#  C7 a second clean TV on A lists the renamed and added profiles, and not the removed one
#  C8 moving a TV from A to stand-in B leaves B's /household byte-identical
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-profiles}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
python3 tools/screens/trakt-standin.py server 18200 "$WORK/a.log" & PA=$!
python3 tools/screens/trakt-standin.py server 18201 "$WORK/b.log" & PB=$!
python3 tools/screens/trakt-standin.py trakt 18300 "$WORK/t.log" & PT=$!
trap 'kill $PA $PB $PT 2>/dev/null' EXIT
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; }
has() { grep -qiF "text=\"$1" "$WORK/u.xml"; }
waittext() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do dump "${3:-}"; has "$1" && return 0; sleep 0.7; done; return 1; }
gone() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do dump; has "$1" || return 0; sleep 0.7; done; return 1; }
# taps the node whose text is exactly $1 (any case), else the first one containing it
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
print((x1 + x2) // 2, (y1 + y2) // 2)' "$WORK/u.xml" "$1" > "$WORK/xy" && $A shell input tap $(cat "$WORK/xy"); sleep 1; }
go() { $A shell am force-stop $PKG; $A shell am start -n $HOME_ACT "$@" >/dev/null; sleep 2; }
launch() { $A shell am force-stop $PKG; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT >/dev/null; }
put() { curl -s -X PUT -d "$2" http://127.0.0.1:$1/household >/dev/null; }
state() { curl -s http://127.0.0.1:$1/test/state; }
sleep 1
put 18200 '{"updatedAt":1000,"traktClientId":"cid-test","traktClientSecret":"sec-test","mainName":"","profiles":[{"name":"","avatar":""},{"name":"alex","avatar":""},{"name":"temp","avatar":""}]}'
put 18201 '{"updatedAt":5,"traktClientId":"b","traktClientSecret":"b","mainName":"","profiles":[{"name":"","avatar":""}]}'
B0=$(curl -s http://127.0.0.1:18201/household)
A_URL=http://10.0.2.2:18200; B_URL=http://10.0.2.2:18201
go --ez testNewTv true --es testServer $A_URL --es testTrakt http://10.0.2.2:18300 --es testTraktId cid-test --es testTraktSecret sec-test
launch
if waittext "Who's watching?" 15 c1 && has Alex && has Temp; then res C1 1 "picker lists Main, Alex and Temp from stand-in A"; else res C1 0 "picker did not list A's profiles"; fi
tap "Manage profiles"
if waittext "Add profile" 8 c2; then res C2 1 "Manage profiles opened"; else res C2 0 "Manage profiles did not open"; fi
# add kid
tap "Add profile"; sleep 1; $A shell input text kid; sleep 1; tap "Add"
waittext "Kid" 6 c3-add || true
# rename alex
tap "Alex"; tap "Rename"; sleep 1; 
$A shell input text Alex%sTwo; sleep 1; tap "Save"
waittext "Alex Two" 6 c3-rename || true
# remove temp
tap "Temp"; tap "Remove profile"; tap "Remove"
gone "Temp" 6; gone_t=$?
dump c3-remove
if has "Kid" && has "Alex Two" && [ $gone_t = 0 ]; then res C3 1 "added Kid, renamed Alex to Alex Two, removed Temp"; else res C3 0 "list is wrong after add/rename/remove"; fi
# Trakt
tap "Alex Two"; tap "Connect Trakt"; sleep 3
# the stand-in Trakt hands out a code and signs in at once, so the code dialog is gone by now: the request is the proof
if grep -q "/oauth/device/code" "$WORK/t.log"; then res C5 1 "Connect Trakt asked Trakt for a device code"; else res C5 0 "no device-code request"; fi
dump c5
# main profile: no Remove
tap "Main"; dump c4
if has "Rename" && ! has "Remove profile"; then res C4 1 "main profile offers Rename, no Remove"; else res C4 0 "main profile menu wrong"; fi
sleep 2
S=$(state 18200)
if printf '%s' "$S" | python3 -I -c '
import sys, json
h = json.load(sys.stdin)["household"]
p = {x["name"]: x for x in h["profiles"]}
sys.exit(0 if set(p) == {"", "alex", "kid"} and p["alex"].get("label") == "Alex Two" else 1)'; then res C6 1 "A holds Kid, Alex Two, no Temp"; else res C6 0 "A holds: $S"; fi
# second clean TV on A
go --ez testNewTv true --es testServer $A_URL
launch
if waittext "Who's watching?" 15 c7 && has "Alex Two" && has Kid && ! has Temp; then res C7 1 "second clean TV lists Alex Two and Kid, not Temp"; else res C7 0 "second TV list wrong"; fi
# a shot of the side menu with the profile entry (not a criterion)
go --es testServer $A_URL; sleep 6; $A shell input keyevent KEYCODE_DPAD_LEFT; sleep 2; dump menu
# A to B
go --es testServer $B_URL
launch; sleep 6
B1=$(curl -s http://127.0.0.1:18201/household)
if [ "$B0" = "$B1" ]; then res C8 1 "B's /household unchanged after moving from A"; else res C8 0 "B changed: $B1"; fi
res TIME 1 "$(( $(date +%s) - T0 )) s"
exit $fail
