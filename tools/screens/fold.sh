#!/usr/bin/env bash
# The quick fold check (Bikram, 2026-11-29): only the collection head folding and opening, on the emulator,
# in under 2 minutes. Opens a collection, then moves Down to the second film and Up to the first, 5 times.
# Reports: Android frame stats over those moves (gfxinfo, compared with main by hand), how often the film list
# was laid out mid-move (gate: 0, debug builds log it), and a screenshot open and folded. Timings go to $OUT/times.txt.
set -u
OUT=${OUT:-fold}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=com.bchoor.marquee
mkdir -p "$OUT"
t0=$(date +%s)
adb install -r "$APK" >/dev/null
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb logcat -c; adb logcat -b crash -c
key() { adb shell input keyevent "$1"; sleep "${2:-0.6}"; }
# Home, side menu, Collections, the first collection
adb shell am force-stop $P
adb shell monkey -p $P -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
sleep 20
key 21; key 20; key 20; key 20; key 20; key 23 10; key 23 0
# the collection fetches its films from the network; wait for them (debug builds log "films shown"), up to 30 s.
# A fetch that fails shows "Couldn't load this collection's films", so open the collection once more (Back, OK):
# an empty answer is not cached, so the second open fetches again. No films after that is a network fault, not a fold result.
films() { for _ in $(seq 30); do adb logcat -d -s Marquee:D | grep -q "films shown" && return 0; sleep 1; done; return 1; }
if ! films; then
  echo "the collection's films did not load in 30 s: opening it once more"
  key 4 3; adb logcat -c; key 23 0
  films || { adb exec-out screencap -p > "$OUT/1-open.png"; echo "the collection's films did not load twice (network): no fold measured"; exit 1; }
fi
sleep 3
adb exec-out screencap -p > "$OUT/1-open.png"
# where the remote is once the collection opens: the focused view and the film list's focusable cards
adb shell dumpsys activity top > "$OUT/top-open.txt"
grep -nE "RecyclerView|IconPill|\.F" "$OUT/top-open.txt" | grep -E "F|RecyclerView" | head -40 | sed 's/^/  top: /'
adb shell dumpsys gfxinfo $P reset >/dev/null
for i in 1 2 3 4 5; do
  key 20 1.4
  [ "$i" = 1 ] && adb exec-out screencap -p > "$OUT/2-folded.png"
  key 19 1.4
done
adb shell dumpsys gfxinfo $P > "$OUT/gfxinfo.txt"
adb logcat -d -s Marquee:D | grep " fold" > "$OUT/layouts.txt"
# a crash ends the walk early: show it
adb logcat -d -b crash > "$OUT/crash.txt"
[ -s "$OUT/crash.txt" ] && { echo "the app crashed:"; grep -m30 -E "FATAL|Exception|Error|at com\.notdxbi|at com\.bchoor" "$OUT/crash.txt"; }
t1=$(date +%s)
echo "test_s=$((t1 - t0))" >> "$OUT/times.txt"

jank=$(grep -m1 "^Janky frames:" "$OUT/gfxinfo.txt")
total=$(grep -m1 "^Total frames rendered:" "$OUT/gfxinfo.txt")
# pct=$(printf '%s' "$jank" | sed -n 's/.*(\([0-9.]*\)%).*/\1/p')
{
  echo "### Fold check"
  echo "- $total"
  echo "- $jank"
  grep -m4 "^[0-9]*th percentile" "$OUT/gfxinfo.txt" | sed 's/^/- /'
  if [ -s "$OUT/layouts.txt" ]; then sed 's/^.*Marquee *: /- /' "$OUT/layouts.txt"; else echo "- list layouts: not logged by this build"; fi
  echo "- test time: $((t1 - t0)) s"
} | tee "$OUT/summary.md"
ok=0
# the frame numbers are compared with main's job by hand: the emulator draws in software (swiftshader),
# so its frames are far slower than any TV's and no fixed bar fits them
# no data is a failure, never a pass: the walk must reach the collection and fold and open it on every move
shut=$(grep -c "fold shut: list layouts" "$OUT/layouts.txt"); opened=$(grep -c "fold open: list layouts" "$OUT/layouts.txt")
echo "- moves measured: $shut shut, $opened open (need 5 each)" | tee -a "$OUT/summary.md"
[ "$shut" -ge 5 ] && [ "$opened" -ge 5 ] || { echo "no fold measured on every move: the walk did not reach the collection's films"; ok=1; }
grep -q "during the move [1-9]" "$OUT/layouts.txt" && { echo "the list was laid out mid-move"; ok=1; }
exit $ok
