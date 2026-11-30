#!/usr/bin/env bash
# Diagnosis: what the remote lands on after Right from a source card (the Jellyfin card first). Reads the focused node
# from uiautomator before and after each key, with a screenshot. Prints the focused node; exit 0.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
mkdir -p "$OUT"
WORK=$(mktemp -d)
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=20 -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$WORK/film.mp4"
(cd "$WORK" && exec python3 -m http.server 8096 >/dev/null 2>&1) &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
T1=$(date +%s)
focused() {
  $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1
  cp "$WORK/u.xml" "$OUT/$1.xml"
  python3 -I -c '
import sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    if n.get("focused") == "true":
        print(n.get("class"), "text=" + repr(n.get("text")), "desc=" + repr(n.get("content-desc")), "focusable=" + n.get("focusable"), "clickable=" + n.get("clickable"), n.get("bounds"))
' "$WORK/u.xml" | tee -a "$OUT/result.txt"
}
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testProviders 1 --es testPick "''" >/dev/null; sleep 2
$A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 4
echo "== start" | tee -a "$OUT/result.txt"; focused s0
$A exec-out screencap -p > "$OUT/s0.png"
# Right along the buttons into the Sources panel, then on: what each Right lands on
for k in 1 2 3 4 5 6 7 8 9 10 11; do
  $A shell input keyevent 22; sleep 1
  echo "== after Right $k" | tee -a "$OUT/result.txt"; focused r$k
  $A exec-out screencap -p > "$OUT/r$k.png"
done
# Down to the next source card, then Right
$A shell input keyevent 4; sleep 1
echo "== Back" | tee -a "$OUT/result.txt"; focused b1
$A shell input keyevent 20; sleep 1
echo "== Down" | tee -a "$OUT/result.txt"; focused d1
$A shell input keyevent 22; sleep 1
echo "== Right" | tee -a "$OUT/result.txt"; focused d2
$A exec-out screencap -p > "$OUT/d2.png"
$A shell am force-stop $PKG; $A shell am start -n $HOME_ACT --es testProviders "''" >/dev/null
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit 0
