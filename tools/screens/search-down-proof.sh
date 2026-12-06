#!/usr/bin/env bash
# Proof run (temporary, debug build): where Down from the Search box leaves the remote while results land.
# Each trial sends a search the way the remote's mic does (box focused, keyboard shut, search starts at once),
# waits D seconds, presses Down once and reads the MarqueeDown trace. Two kinds:
#   empty: a search with no rows on screen first (a nonsense query clears them)
#   held:  a new search over the old rows (dune -> batman)
# Results: $OUT/log.txt and $OUT/summary.txt. Under 2 minutes.
set -u
OUT=${OUT:-search-down-proof}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
S=$P/com.notdxbi.dxbi.tv.marquee.SearchActivity
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
mkdir -p "$OUT"
t0=$(date +%s)
[ -f "$APK" ] && $A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0
$A shell am force-stop $P
$A shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 8
ask() { $A shell am start -a android.intent.action.SEARCH -n $S --es query "'$1'" >/dev/null 2>&1; }
$A logcat -c
ask dune; sleep 4; $A shell input keyevent 4 >/dev/null 2>&1; ask dune; sleep 4
for d in 0 0.3 0.6 0.9 1.2 1.5; do
  ask qqxjzv; sleep 2.5
  $A shell log -t MarqueeDown "trial empty d=$d"
  ask dune; sleep "$d"; $A shell input keyevent 20; sleep 1
  ask dune; sleep 3
  $A shell log -t MarqueeDown "trial held d=$d"
  ask batman; sleep "$d"; $A shell input keyevent 20; sleep 1
  ask dune; sleep 3
  [ $(( $(date +%s) - t0 )) -gt 105 ] && break
done
$A logcat -d -s MarqueeDown Marquee > "$OUT/log.txt"
grep -E "trial|press|after300|entry" "$OUT/log.txt" | sed 's/^.*MarqueeDown: //; s/^.*Marquee: //' > "$OUT/summary.txt"
echo "--- where the remote ended (after300):"
grep -o "after300 focus=[A-Za-z]*" "$OUT/summary.txt" | sort | uniq -c
echo "test_s=$(( $(date +%s) - t0 ))"
