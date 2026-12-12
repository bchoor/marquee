#!/usr/bin/env bash
# A show opened from Home's Continue watching opens on the show page, even when its library entry was not written as
# "series" (release smoke check of 0.2.23: South Park came up on the movie page). One agreed check, under 2 minutes:
#  C1 Continue watching holds Breaking Bad stored as type "movie" with spot tt0903747:1:2 (testShowType movie);
#     OK on that card (the first, where Home lands) opens the show page: an "Episode page" button, no "Play from the start"
# Read from a uiautomator dump. Prints PASS/FAIL.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
T1=$(date +%s)
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --ez testLibrary true --es testShowType movie >/dev/null; sleep 6
$A exec-out screencap -p > "$OUT/c1-home.png"
$A shell input keyevent 23; sleep 4
$A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1
cp "$WORK/u.xml" "$OUT/c1-title.xml"
$A exec-out screencap -p > "$OUT/c1-title.png"
top=$($A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1)
ep=$(grep -c 'content-desc="Episode page"' "$WORK/u.xml"); restart=$(grep -c 'content-desc="Play from the start"' "$WORK/u.xml")
if [ "$top" = TitleActivity ] && [ "$ep" -ge 1 ] && [ "$restart" = 0 ]; then res C1 1 "$top: Episode page $ep, Play from the start $restart (show page)"
else res C1 0 "$top: Episode page $ep, Play from the start $restart"; fi
$A shell am force-stop $PKG
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
