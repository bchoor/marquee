#!/usr/bin/env bash
# C4 of title-filter.sh alone (Bikram allowed one ~30 s re-run, 2026-11-30), same hooks. Sources are stand-ins (debug hooks testSources/testOrder and testProviders); what is ticked
# is read from the log (MarqueeFilter: key=<title> on=<ticked>), focus and chips from the screen (uiautomator).
#  C1  show page, remote on "More": OK puts the remote on the first new source card, not the season strip
#  C2  clouddl ticked on the show page: the player Sources panel of that episode has clouddl ticked
#  C3b the player Sources panel of another episode of the same show has clouddl ticked too
#  C3  another title opened after it: nothing ticked
#  C4  a ticked chip no source has (Newshosting): the sheet shows it, OK unticks it, nothing ticked after
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
OVER_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.SourcesOverlayActivity
SHOW="--es id tt0903747 --es type series --es name Show"
mkdir -p "$OUT"
WORK=$(mktemp -d)
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
ticked() { $A logcat -d -s MarqueeFilter:I | grep -o 'key=.*' | tail -1; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
home() { $A shell am start -n $HOME_ACT "$@" >/dev/null; sleep 2; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1; }
# the centre of the last node whose text is $1 (a sheet chip comes after the pill in the tree)
tap() {
  dump
  xy=$(python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
n = [n for n in ET.parse(sys.argv[1]).iter("node") if n.get("text") == sys.argv[2]]
if n:
    a = list(map(int, re.findall(r"\d+", n[-1].get("bounds")))); print((a[0] + a[2]) // 2, (a[1] + a[3]) // 2)
' "$WORK/u.xml" "$1")
  [ -n "$xy" ] && $A shell input tap $xy
  [ -n "$xy" ]
}

# C4: Newshosting ticked for the test film, which has no Newshosting source
# a fresh start: Home reads its test extras only when it is created
stop; home --es testProviders 2 --es testPick Newshosting
$A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name Film >/dev/null; sleep 2
b=$(ticked)
tap Newshosting; sleep 1
# the pill and the sheet chip both read Newshosting once the sheet is open; tap the chip (the last)
shown=0; tap Newshosting && [ "$(grep -o 'text="Newshosting"' "$WORK/u.xml" | wc -l)" -ge 2 ] && shown=1; sleep 1
a=$(ticked)
$A shell screencap -p /sdcard/p3.png; $A pull /sdcard/p3.png "$OUT/p3-unticked.png" >/dev/null
if [ "$b" = "key=tt0111161 on=Newshosting" ] && [ "$shown" = 1 ] && [ "$a" = "key=tt0111161 on=" ]; then res C4 1 "before '$b', chip in sheet, after '$a'"; else res C4 0 "before '$b', chip in sheet $shown, after '$a'"; fi

stop; home --es testProviders "''" --es testSources "''" --es testPick "''"
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
