#!/usr/bin/env bash
# Runs inside the emulator step of .github/workflows/screens.yml.
# SCREENS is "full" (the whole walk plus the scrub card) or a list of criteria test files,
# each capped at 120 s (REVIEW.md). Times go to the job summary, one line per phase.
set -x
SUM=${GITHUB_STEP_SUMMARY:-/dev/null}
now() { date +%s; }
booted=$(now)
adb shell wm size; adb shell wm density
t=$(now)
adb install -r app/build/outputs/apk/full/debug/app-full-debug.apk
installed=$(now)
# the TVs keep window and transition animations off, animator on (see the maintainer, 2026-11-26)
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
walk=0
tests=""
if [ "${SCREENS:-full}" = full ]; then
  s=$(now)
  OUT=screens bash tools/screens/capture.sh tools/screens/steps.txt || walk=1
  OUT=screens timeout 240 bash tools/screens/scrub.sh </dev/null
  tests="| full walk + scrub card | $(( $(now) - s )) s |"
else
  for f in $SCREENS; do
    s=$(now)
    OUT=screens/$(basename "$f" .txt) timeout 120 bash tools/screens/capture.sh "$f"; rc=$?
    d=$(( $(now) - s ))
    if [ $rc -eq 124 ]; then echo "::error::$f went over 120 s"; walk=1; res="over 120 s, fail"
    elif [ $rc -ne 0 ]; then walk=1; res="fail"
    else res="pass"; fi
    tests="$tests
| test $f ($res) | $d s |"
  done
fi
adb logcat -d -s AndroidRuntime:E Marquee:* > screens/logcat.txt || true
# the crashes as text in the job log, so a run can be read without the artifact
echo '--- crash buffer ---'; adb logcat -d -b crash | head -60 || true
echo '--- AndroidRuntime FATAL ---'; grep -A12 FATAL screens/logcat.txt | head -60 || true
echo '--- Marquee search log ---'; grep -E 'search "|people "' screens/logcat.txt | head -20 || true
echo '--- end ---'
# the stats-details and runtime screenshots as base64 text in the job log, for a reviewer who cannot download the artifact
for png in screens/stats-details/*.png screens/runtime/*.png screens/search-rest/*.png; do
  [ -f "$png" ] || continue
  echo "--- PNG $(basename "$png") ---"; base64 -w 100 "$png"; echo "--- END PNG ---"
done
{
  echo "| Phase | Time |"
  echo "|---|---|"
  echo "| Debug APK build | ${BUILD_SECS:-?} s |"
  echo "| Emulator setup and boot | $(( booted - ${EMU_START:-$booted} )) s |"
  echo "| Install APK | $(( installed - t )) s |"
  echo "$tests"
} >> "$SUM"
# a failed check or a test over 120 s fails the run (after the screenshots and the log are saved)
exit $walk
