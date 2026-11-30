#!/usr/bin/env bash
# The title page's Sources panel shows a source the player found dead, as the player's Sources panel does (Bikram,
# 2026-11-30: DOWN showed over the video only). Both are one panel (SourcesAdapter; the player's is TitleActivity as
# SourcesOverlayActivity), so the check is the title page left behind while a source is marked DOWN, then come back to.
# Stand-ins (debug hook testProviders "2"); the debug broadcast com.bchoor.marquee.DEAD marks a key DOWN as Play does.
#  C1 the title page opens with no DOWN chip
#  C2 the page stopped (Home key), the Real-Debrid source marked DOWN, the page back: its card shows DOWN and is the last card
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
RD=0123456789abcdef0123456789abcdef01234567/0@Real-Debrid
mkdir -p "$OUT"
WORK=$(mktemp -d)
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
cards() {
  $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1
  python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    d = n.get("content-desc", "")
    if re.match(r"^(4K|\d+p|\?) ", d):
        print(d + " :: " + "|".join(m.get("text") for m in n.iter("node") if m.get("text")))
' "$WORK/u.xml"
}

$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testProviders 2 --es testPick "''" >/dev/null; sleep 2
$A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 3
c=$(cards); echo "$c" > "$OUT/cards-1.txt"
$A shell screencap -p /sdcard/p1.png; $A pull /sdcard/p1.png "$OUT/p1-before.png" >/dev/null
n=$(echo "$c" | grep -c ' :: '); d=$(echo "$c" | grep -c '|DOWN|')
if [ "$n" -ge 2 ] && [ "$d" = 0 ]; then res C1 1 "$n cards, none DOWN"; else res C1 0 "$n cards, $d DOWN: $c"; fi

$A shell input keyevent KEYCODE_HOME; sleep 1
$A shell am broadcast -a com.bchoor.marquee.DEAD --es key "$RD" >/dev/null
# the same title page back to the front (no new page: a new one would draw DOWN from scratch)
$A shell am start -n $TITLE_ACT --activity-reorder-to-front >/dev/null; sleep 2
$A shell dumpsys activity activities | grep -m1 -E "mResumedActivity|topResumedActivity" | tee "$OUT/resumed.txt"
c=$(cards); echo "$c" > "$OUT/cards-2.txt"
$A shell screencap -p /sdcard/p2.png; $A pull /sdcard/p2.png "$OUT/p2-after.png" >/dev/null
rdd=$(echo "$c" | grep '|RD$' | grep -c '|DOWN|'); last=$(echo "$c" | grep ' :: ' | tail -1)
if [ "$rdd" = 1 ] && echo "$last" | grep -q '|RD$'; then res C2 1 "Real-Debrid card DOWN and last"; else res C2 0 "RD DOWN $rdd, last card: $last"; fi

$A shell am start -n $HOME_ACT --es testProviders "''" >/dev/null
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
