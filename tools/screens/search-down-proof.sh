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
P=dev.icaruslab.marquee
S=$P/dev.icaruslab.marquee.marquee.SearchActivity
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
mkdir -p "$OUT"
t0=$(date +%s)
[ -f "$APK" ] && $A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0
$A shell am force-stop $P
$A shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 8
# the words reach Search (its "search intent" line) before the clock for the press starts: am start returns before
# the screen has taken them, and taking them puts the remote back on the box (as the mic does)
ask() {
  local n; n=$($A logcat -d -s MarqueeVoice | grep -c "search intent")
  $A shell am start -a android.intent.action.SEARCH -n $S --es query "'$1'" >/dev/null 2>&1
  # NOWAIT=1: press without waiting, as a Down pressed while spoken words are still on their way (reported raw)
  [ "${NOWAIT:-0}" = 1 ] && return 0
  for _ in $(seq 1 40); do [ "$($A logcat -d -s MarqueeVoice | grep -c "search intent")" -gt "$n" ] && return 0; sleep 0.1; done
}
$A logcat -c
ask dune; sleep 6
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
$A logcat -d -s MarqueeDown Marquee MarqueeVoice MarqueeFocus > "$OUT/log.txt"
grep -E "trial|press|after300|entry" "$OUT/log.txt" | sed 's/^.*MarqueeDown: //; s/^.*Marquee: //' > "$OUT/summary.txt"
echo "--- where the remote ended (after300):"
grep -o "after300 focus=[A-Za-z]*" "$OUT/summary.txt" | sort | uniq -c
# C1: no press may end on the bare list or nowhere, and none with rows already given may stay on the box
python3 - "$OUT/summary.txt" <<'PY' | tee "$OUT/c1.txt"
import re, sys
lines = open(sys.argv[1]).read().splitlines()
press = {m.group(1): m for l in lines if (m := re.match(r"#(\d+) press .* rows=(\d+)", l))}
bad = stuck = 0; n = 0
for l in lines:
    m = re.match(r"#(\d+) after300 focus=(\w+)", l)
    if not m: continue
    n += 1
    if m.group(2) in ("RecyclerView", "null"): bad += 1
    elif m.group(2) == "SearchAutoComplete" and m.group(1) in press and int(press[m.group(1)].group(2)) > 0: stuck += 1
print(f"{'PASS' if n and not bad and not stuck else 'FAIL'} C1: presses={n} bare-list/nowhere={bad} stayed-on-box-with-rows={stuck}")
PY
echo "test_s=$(( $(date +%s) - t0 ))"
