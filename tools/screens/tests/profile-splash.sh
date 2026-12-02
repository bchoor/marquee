#!/usr/bin/env bash
# Profile cards along the bottom of the splash (Bikram, 2026-12-02), the agreed checks, under 2 minutes.
# Stand-in profiles only (Main and Living room, no server, no Trakt). Read from the app's debug log
# (MarqueeSplash, MarqueeProfile), uiautomator dumps and its prefs (run-as). Prints PASS/FAIL per check.
#  C1 opened from the TV home screen with two profiles: a card per profile, then Manage profiles last, the remote on the profile in use
#  C2 every card starts below the MARQUEE word (the splash logs where its lockup ends)
#  C3 Right + OK while the animation still runs (splash clock under 4700 ms): Living room becomes the profile, Home's rows reload for it
#  C4 that pick reveals Home no later than a single-profile launch (no cards) + 300 ms
#  C5 no pick: at 8 s the cards are still up and Home is not shown; OK then shows Home within 1 s; Back shows it with the profile unchanged
#  C6 OK on Manage profiles opens the Manage profiles dialog
#  C7 one profile, or opened another way than from the TV home screen: no cards, Home as before
#  C8 a profile with no Trakt picture shows the letter ring
#  C9 splash screenshots at about 1 s, 3.9 s and 4.7 s for the before/after comparison (compared by the reviewer above the lockup line)
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/splash-$1.xml"; $A exec-out screencap -p > "$OUT/splash-$1.png"; }
log() { $A logcat -d -s MarqueeProfile:I MarqueeSplash:I 2>/dev/null; }
# waits up to $2 s for a log line matching $1
waitlog() { local n=0; while [ $n -lt $(( $2 * 5 )) ]; do log | grep -q "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
# the last "<key>=<number>" in the log lines matching $1
num() { log | grep "$1" | tail -1 | sed -n "s/.*$2=\([0-9]*\).*/\1/p"; }
pref() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | grep "name=\"$1\"" | sed 's/.*">//; s/<\/string>//'; }
main() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT --ez testSplash true >/dev/null; }
seed() { $A shell am force-stop $PKG; $A shell am start -n $HOME_ACT --es testProfile "$1" --es testProfiles "$2" >/dev/null; sleep 3; }
# "x1 y1 x2 y2 focused" of the node with that content-desc
box() { python3 - "$WORK/u.xml" "$1" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for m in re.finditer(r'<node [^>]*>', x):
    n = m.group(0)
    if 'content-desc="%s"' % sys.argv[2] not in n: continue
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    print(b.group(1), b.group(2), b.group(3), b.group(4), 'focused="true"' in n); break
PY
}

# --- C7a + C4 baseline: one profile, opened from the TV home screen
seed "''" "''"
main; sleep 7.5
base=$(num "reveal t=" t)
c7a=$(log | grep -c "MarqueeProfile: cards")
dump c7-single
[ -n "$base" ] && [ "$c7a" = 0 ] && ok=1 || ok=0
res C7a $ok "one profile: cards shown $c7a times, Home revealed at ${base:-never} ms"

# --- C1, C2, C8, C9, C3, C4: two profiles (Main in use, Living room)
seed "''" living-room
main
# the keys go from the TV itself the moment the cards are in (a round trip through adb lands too late for the 1.3 s window)
# (the TV's own log stream, read line by line: no polling)
$A shell "timeout 12 sh -c 'logcat -s MarqueeProfile:I | while read l; do case \"\$l\" in *cards*) input keyevent 22 23; exit;; esac; done'" &
KEYS=$!
sleep 0.9; $A exec-out screencap -p > "$OUT/splash-t1.png"
sleep 2.8; $A exec-out screencap -p > "$OUT/splash-t39.png"
sleep 0.6; $A exec-out screencap -p > "$OUT/splash-t47.png"
wait $KEYS
sleep 4
L=$(log); echo "$L" > "$OUT/log-c3.txt"
cardsAt=$(echo "$L" | grep "MarqueeProfile: cards" | head -1 | sed -n 's/.*cards t=\([0-9]*\).*/\1/p')
names=$(echo "$L" | grep "MarqueeProfile: cards" | head -1 | sed -n 's/.*names=//p')
picked=$(echo "$L" | grep "picked Living room" | sed -n 's/.*t=\([0-9]*\).*/\1/p' | tail -1)
reloaded=$(echo "$L" | grep -c "home rows for Living room")
reveal=$(echo "$L" | grep "reveal t=" | tail -1 | sed -n 's/.*t=\([0-9]*\).*/\1/p')
now=$(pref profile)
[ -n "$picked" ] && [ "$picked" -lt 4700 ] && [ "$now" = living-room ] && [ "$reloaded" -ge 1 ] && ok=1 || ok=0
res C3 $ok "picked Living room at ${picked:-never} ms (cards at ${cardsAt:-never} ms), profile now '$now', Home rows reloaded for it: $reloaded"
[ -n "$reveal" ] && [ -n "$base" ] && [ "$reveal" -le $((base + 300)) ] && ok=1 || ok=0
res C4 $ok "Home revealed at ${reveal:-never} ms after the pick; one-profile launch ${base:-?} ms"
echo "$L" | grep -q "avatar Living room: letter" && ok=1 || ok=0
res C8 $ok "no Trakt picture: $(echo "$L" | grep -o 'avatar Living room: [a-z]*' | head -1)"

# --- C1, C2, C5: Living room in use now; no key for 8 s, then OK
main; T8=$(( $(date +%s%N) / 1000000 + 8200 ))
waitlog "MarqueeProfile: cards" 8
sleep 1; dump c1
lock=$(num "lockupBottom=" lockupBottom)
m=$(box Main); lr=$(box "Living room"); mg=$(box "Manage profiles")
echo "Main: $m / Living room: $lr / Manage: $mg / lockup bottom $lock" | tee "$OUT/c1-boxes.txt"
set -- $m; mx=${1:-0}; my=${2:-0}
set -- $lr; lx=${1:-0}; ly=${2:-0}; lf=${5:-False}
set -- $mg; gx=${1:-0}; gy=${2:-0}
[ "$mx" -gt 0 ] && [ "$lx" -gt "$mx" ] && [ "$gx" -gt "$lx" ] && [ "$lf" = True ] && ok=1 || ok=0
res C1 $ok "cards left to right: Main x=$mx, Living room x=$lx, Manage profiles x=$gx; the remote on Living room: $lf"
[ -n "$lock" ] && [ "$my" -gt "$lock" ] && [ "$ly" -gt "$lock" ] && [ "$gy" -gt "$lock" ] && ok=1 || ok=0
res C2 $ok "card tops $my, $ly, $gy below the lockup's bottom ${lock:-?}"
# until about 8 s since the launch
while [ $(( $(date +%s%N) / 1000000 )) -lt $T8 ]; do sleep 0.2; done
dump c5-8s
early=$(log | grep -c "reveal t=")
grep -qF 'content-desc="Living room"' "$WORK/u.xml" && up=1 || up=0
$A shell input keyevent 23
sleep 2
pk=$(num "picked" t); rv=$(num "reveal t=" t)
[ "$up" = 1 ] && [ "$early" = 0 ] && [ -n "$pk" ] && [ -n "$rv" ] && [ $((rv - pk)) -le 1000 ] && ok=1 || ok=0
res C5a $ok "at 8 s: cards up $up, Home shown before OK $early times; OK at ${pk:-never} ms, Home shown at ${rv:-never} ms"

# --- C6, C5b: Right twice to Manage profiles, OK; Back closes it; Back on the cards keeps Living room
main
waitlog "MarqueeProfile: cards" 8
$A shell input keyevent 22 22 23
sleep 1.5; dump c6
grep -qi 'text="Add profile"' "$WORK/u.xml" && ok=1 || ok=0
res C6 $ok "OK on Manage profiles: the Manage profiles dialog (its Add profile button) is up; on screen: $(grep -o ' text="[^"][^"]*"' "$WORK/u.xml" | sort -u | tr '\n' ' ')"
$A shell input keyevent 4
sleep 1.5
$A shell input keyevent 4
sleep 2
rv=$(num "reveal t=" t); now=$(pref profile)
[ -n "$rv" ] && [ "$now" = living-room ] && ok=1 || ok=0
res C5b $ok "Back: Home shown at ${rv:-never} ms, profile still '$now'"

# --- C7b: two profiles, opened another way (not from the TV home screen): no cards
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --ez testSplash true >/dev/null; sleep 7
c7b=$(log | grep -c "MarqueeProfile: cards"); rv=$(num "reveal t=" t)
[ "$c7b" = 0 ] && [ -n "$rv" ] && ok=1 || ok=0
res C7b $ok "not from the TV home screen: cards shown $c7b times, Home revealed at ${rv:-never} ms"
dump c7-other
$A shell am force-stop $PKG
exit $fail
