#!/usr/bin/env bash
# Sources focus and the per-title filter (Bikram, 2026-11-30), the agreed checks, under 1 minute (the Test workflow runs
# it twice, after and before). Sources are stand-ins (debug hooks testSources/testOrder and testProviders); what is ticked
# is read from the log (MarqueeFilter: key=<title> on=<ticked>), focus and chips from the screen (uiautomator).
#  C1  show page, remote on "More": OK puts the remote on the first new source card, not the season strip
#  C2  Add-on B ticked on the show page: the player Sources panel of that episode has Add-on B ticked
#  C3b the player Sources panel of another episode of the same show has Add-on B ticked too
#  C3  another title opened after it: nothing ticked
#  C4  a ticked chip no source has (Newshosting): the sheet shows it, OK unticks it, nothing ticked after
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
OVER_ACT=$PKG/dev.icaruslab.marquee.marquee.SourcesOverlayActivity
SHOW="--es id tt0903747 --es type series --es name Show"
mkdir -p "$OUT"
WORK=$(mktemp -d)
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
ticked() { $A logcat -d -s MarqueeFilter:D | grep -o 'key=.*' | tail -1; }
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

# C1: eight 1080p stand-ins, five shown and "More · 3 other sources"; ▶ onto the sources, ▼ to More, OK
stop; home --es testProviders "''" --es testSources http://10.0.2.2:8096 --es testOrder a,b,c,d,e,f,g,h
$A shell am start -n $TITLE_ACT $SHOW --es videoId tt0903747:1:1 >/dev/null; sleep 4
$A shell input keyevent DPAD_RIGHT; for i in 1 2 3 4 5 6 7 8; do $A shell input keyevent DPAD_DOWN; done
$A shell input keyevent DPAD_CENTER; sleep 1.5
dump
f=$(python3 -I -c '
import sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    if n.get("focused") == "true": print((n.get("content-desc") or n.get("text") or n.get("class"))[:60])
' "$WORK/u.xml")
$A shell screencap -p /sdcard/p1.png; $A pull /sdcard/p1.png "$OUT/p1-after-more.png" >/dev/null
if echo "$f" | grep -qE '^(4K|[0-9]+p|\?) '; then res C1 1 "focus on a source card: $f"; else res C1 0 "focus on '$f'"; fi

# C2, C3b: Add-on B ticked on the show page, then the player Sources panel of episode 2 and of episode 1
stop; home --es testProviders 2 --es testSources "''" --es testPick "''"
$A shell am start -n $TITLE_ACT $SHOW --es videoId tt0903747:1:1 >/dev/null; sleep 3
tap "All  ·  Any quality"; sleep 1; tap "Add-on B"; sleep 1
page=$(ticked)
$A shell am start -n $OVER_ACT $SHOW --es videoId tt0903747:1:2 --ez episodePage true >/dev/null; sleep 2
ep2=$(ticked)
$A shell am start -n $OVER_ACT $SHOW --es videoId tt0903747:1:1 --ez episodePage true >/dev/null; sleep 2
ep1=$(ticked)
$A shell screencap -p /sdcard/p2.png; $A pull /sdcard/p2.png "$OUT/p2-overlay-addon-b.png" >/dev/null
if [ "$page" = "key=tt0903747 on=Add-on B" ] && [ "$ep1" = "key=tt0903747 on=Add-on B" ]; then res C2 1 "page '$page', panel E1 '$ep1'"; else res C2 0 "page '$page', panel E1 '$ep1'"; fi
if [ "$ep2" = "key=tt0903747 on=Add-on B" ]; then res C3b 1 "panel E2 '$ep2'"; else res C3b 0 "panel E2 '$ep2'"; fi

# C3: another title, same app run
$A shell am start -n $TITLE_ACT --es id tt0068646 --es type movie --es name Other >/dev/null; sleep 2
o=$(ticked)
if [ "$o" = "key=tt0068646 on=" ]; then res C3 1 "'$o'"; else res C3 0 "'$o'"; fi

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
