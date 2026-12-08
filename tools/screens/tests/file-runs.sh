#!/usr/bin/env bash
# A feednet (streammount) card's own running time, read from its file when the remote rests on it (Bikram, 2026-12-08 card
# "The app, per focused card"). Stand-ins: two feednet cards shaped as marquee-server's streammount streams (debug hook
# testfeednet), files of 6 min and 2 min served by scrub-maker.py. Read from the screen (uiautomator) and tag MarqueeRuns:
#   C4 the card the remote rests on shows its file's length ("6m"), with no "≈"; the log says "length 6 min read"
#   C5 a card the remote never rested on is not read (one "length" line only), and keeps the title's "≈" guess
#   C6 resting on the second card reads it too: "2m" shown, no "≈" left on either card
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
PORT=${SOURCE_PORT:-8196}
mk() { ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=$2" -c:v libx264 -preset ultrafast -g 20 -qp 30 -pix_fmt yuv420p "$WORK/films/$1" </dev/null; }
mk long.mkv 360; mk short.mkv 120
SOURCE_PORT=$PORT MARQUEE_PORT=$((PORT + 1)) python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$OUT/file-runs-server.log" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null; $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testfeednet "" >/dev/null 2>&1' EXIT
R=0
res() { if [ "$2" = 1 ]; then echo "$1 PASS: $3"; else echo "$1 FAIL: $3"; R=1; fi; }
key() { $A shell input keyevent "$1"; sleep 0.5; }
texts() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep -o 'text="[^"]*"' | sed 's/text=//'; }
focused() { $A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'focused="true"' | grep -o 'content-desc="[^"]*"' | head -1; }
runs() { $A logcat -d -s MarqueeRuns:I | grep MarqueeRuns; }
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testfeednet "http://10.0.2.2:$PORT" --ez testAddons false >/dev/null; sleep 2
$A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 3
echo "before: $(texts | grep -E '≈|^"[0-9]+h? ?[0-9]*m"$' | tr '\n' ' ')"
# onto the first card and rest there
# (Right along the action row until the remote is on the first card: its description ends with the provider; the screen is read after each press)
for n in 1 2 3 4 5 6 7 8; do key 22; T=$(texts); focused | grep -q 'feednet"' && break; done
echo "focus after $n Right: $(focused)"
sleep 3
T=$(texts)
echo "after rest on card 1: $(echo "$T" | grep -E '≈|^"[0-9]+h? ?[0-9]*m"$' | tr '\n' ' ')"; echo "$(runs)"
c4=0; echo "$T" | grep -qx '"6m"' && runs | grep -q "length 6 min read" && c4=1
res C4 $c4 "card 1 shows its file's 6m, log: $(runs | grep -c 'length') length line(s)"
c5=0; [ "$(runs | grep -c 'length .* min read')" = 1 ] && ! echo "$T" | grep -qx '"2m"' && c5=1
res C5 $c5 "card 2 not read while the remote was elsewhere ($(echo "$T" | grep -c '≈') ≈ left)"
key 20; sleep 3
T=$(texts)
echo "after rest on card 2: $(echo "$T" | grep -E '≈|^"[0-9]+h? ?[0-9]*m"$' | tr '\n' ' ')"; echo "$(runs)"
c6=0; echo "$T" | grep -qx '"2m"' && echo "$T" | grep -qx '"6m"' && ! echo "$T" | grep -q '≈' && c6=1
res C6 $c6 "card 2 shows 2m, no ≈ left"
$A shell am force-stop $PKG
exit $R
