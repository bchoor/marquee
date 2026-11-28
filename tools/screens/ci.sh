#!/usr/bin/env bash
# Runs inside the emulator step of .github/workflows/screens.yml
set -x
adb shell wm size; adb shell wm density
adb install -r app/build/outputs/apk/full/debug/app-full-debug.apk
# the TVs keep window and transition animations off, animator on (see Bikram, 2026-11-26)
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
OUT=screens bash tools/screens/capture.sh tools/screens/steps.txt; walk=$?
OUT=screens timeout 240 bash tools/screens/scrub.sh </dev/null
adb logcat -d -s AndroidRuntime:E Marquee:* > screens/logcat.txt || true
# a failed FOCUS check fails the run (after the screenshots and the log are saved)
exit $walk
