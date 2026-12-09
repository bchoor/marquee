#!/usr/bin/env bash
# Daily-show source filter (Bikram, 2026-12-04: Jeopardy listed "sources that are outside of the dates").
# Stand-in add-on (debug hook testDaily): "1" rows go through the episode filter, "raw" they do not (fail-first).
# Opens each page as an episode page, counts the source cards on screen (uiautomator) and reads the kept file names (MarqueeDaily log).
#  C1 Jeopardy tt0159881:2026:204 (Dec 1): exactly 3 cards, the two 2026.12.01 files and the undated Special
#  C2 a normal show, S03E05 (Seinfeld tt0098904:3:5): exactly 2 cards, S03E05 and S03 Complete
#  C3 a film (tt0111161): all 3 cards
# Usage: daily-show.sh [1|raw]. Prints PASS/FAIL per check.
set -u
MODE=${1:-1}
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
mkdir -p "$OUT"; WORK=$(mktemp -d); T1=$(date +%s); fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }
cards() {
  $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1
  python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    d = n.get("content-desc", "")
    if re.match(r"^(4K|\d+p|\?) ", d): print(d)
' "$WORK/u.xml"
}
open() { # $1 show id, $2 type, $3 videoId (empty for a film)
  $A shell am force-stop $PKG; $A logcat -c
  $A shell am start -n $HOME_ACT --es testDaily "$MODE" >/dev/null; sleep 2
  if [ -n "$3" ]; then $A shell am start -n $TITLE_ACT --es id "$1" --es type "$2" --es name "'Test'" --es videoId "$3" --ez episodePage true >/dev/null
  else $A shell am start -n $TITLE_ACT --es id "$1" --es type "$2" --es name "'Test'" >/dev/null; fi
  sleep 6
}
kept() { $A logcat -d -s MarqueeDaily:D | grep -o 'video=.*' | tail -1; }
check() { # $1 name, $2 expected card count, $3 expected kept names joined by " | "
  local c n k; c=$(cards); n=$(printf '%s\n' "$c" | grep -c .); k=$(kept)
  $A shell screencap -p /sdcard/d.png; $A pull /sdcard/d.png "$OUT/$1-$MODE.png" >/dev/null
  if [ "$n" = "$2" ] && [ "${k#*: }" = "$3" ]; then res "$1" 1 "$n cards; $k"; else res "$1" 0 "$n cards (want $2); $k"; fi
}
open tt0159881 series tt0159881:2026:204
check C1 3 "Jeopardy 2026.12.01 1080p HDTV H264 | Jeopardy.2026.12.01.1080p.WEB.h264 | Jeopardy.Special.1080p.HDTV"
open tt0098904 series tt0098904:3:5
check C2 2 "Show.S03E05.1080p.WEB | Show.S03.Complete.1080p"
open tt0111161 movie ""
check C3 3 "Film.2160p.WEB.mkv | Film.1080p.BluRay.mkv | Film.1080p.WEB.mkv"
$A shell am start -n $HOME_ACT --es testDaily "''" >/dev/null
echo "time $(( $(date +%s) - T1 )) s"; exit $fail
