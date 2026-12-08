#!/usr/bin/env bash
# feednet (streammount) cards' own running time and languages, read from their files automatically, one at a time, in
# list order (Bikram, 2026-12-08 16:20 UTC: "I want it to be automatically done ... just do one at a time ... go in
# sequence one at a time"). Stand-ins (debug hook testfeednet): two feednet cards shaped as marquee-server's streammount
# streams, files of 6 min (audio tagged fre + eng) and 2 min (audio untagged, release name says FRENCH), served slowly
# (32 KB/s, so each 64 KB read takes ~2 s) by scrub-maker.py; and a swarmio-style card whose title carries 🇬🇧 / 🇮🇹.
# The remote is never moved. Read from tag MarqueeRuns and the screen (uiautomator, once the reads are done):
#   C1 with no key pressed, both feednet cards end with their own time ("6m", "2m"), no "≈" left on them
#   C2 one at a time, in list order: the long file's read ends before the short file's read starts
#   C3 a card waiting for its read pulses ("·°·", log "(pulsing)"), and stops once its time is in
#   C4 the long card shows 🇫🇷 and 🇬🇧 (its file's audio tracks)
#   C5 the short card shows 🇫🇷 (its release name) and nothing more (its tracks are untagged)
#   C6 the swarmio card shows 🇬🇧 and 🇮🇹 (its title's flags)
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
PORT=${SOURCE_PORT:-8196}
mkv() { ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=$2" "${@:3}" -c:v libx264 -preset ultrafast -g 20 -qp 30 -pix_fmt yuv420p -c:a aac -shortest "$WORK/films/$1" </dev/null; }
mkv long.mkv 360 -f lavfi -i "sine=duration=360" -f lavfi -i "sine=duration=360" -map 0:v -map 1:a -map 2:a -metadata:s:a:0 language=fre -metadata:s:a:1 language=eng
mkv short.mkv 120 -f lavfi -i "sine=duration=120" -map 0:v -map 1:a
SOURCE_BYTES_PER_S=32768 SOURCE_PORT=$PORT MARQUEE_PORT=$((PORT + 1)) python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$OUT/file-runs-server.log" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null; $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testfeednet "" >/dev/null 2>&1' EXIT
R=0
res() { if [ "$2" = 1 ]; then echo "$1 PASS: $3"; else echo "$1 FAIL: $3"; R=1; fi; }
texts() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep -o 'text="[^"]*"' | sed 's/text=//'; }
runs() { $A logcat -d -v epoch -s MarqueeRuns:* | grep MarqueeRuns; }
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testfeednet "http://10.0.2.2:$PORT" --ez testAddons false --ez testDebugLogging true >/dev/null; sleep 2
$A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null
# no key pressed from here on; the reads take ~2 s each
sleep 9
T=$(texts)
L=$(runs)
echo "--- log"; echo "$L" | grep -v ' D ' ; echo "$L" | grep ' D ' | grep -E 'pulsing' | head -4; echo "$L" | grep ' D ' | tail -3
echo "--- screen: $(echo "$T" | grep -E '≈|·°·|^"[0-9]+h? ?[0-9]*m"$' | tr '\n' ' ')"
# (the swarmio card has no file to read, so it keeps the title's ≈; only the feednet cards' last lines count)
UL=$(echo "$L" | grep -E 'card Test.Event.(long|FRENCH.short).mkv: ' )
ul=$(echo "$UL" | grep 'card Test.Event.long.mkv: ' | tail -1); us=$(echo "$UL" | grep 'card Test.Event.FRENCH.short.mkv: ' | tail -1)
c1=0; echo "$T" | grep -qx '"6m"' && echo "$T" | grep -qx '"2m"' && echo "$ul" | grep -q ': 6m |' && echo "$us" | grep -q ': 2m |' && c1=1
res C1 $c1 "both feednet cards show their own time with no key pressed (long: ${ul##*: }, short: ${us##*: })"
# reads: start lines ("reading") and end lines ("read in"), with epoch times
S=$(echo "$L" | grep 'reading a file' | awk '{print $1}'); E=$(echo "$L" | grep 'read in' | awk '{print $1}')
s2=$(echo "$S" | sed -n 2p); e1=$(echo "$E" | sed -n 1p); first=$(echo "$L" | grep 'read in' | head -1)
c2=0; [ "$(echo "$S" | grep -c .)" = 2 ] && [ -n "$s2" ] && python3 -c "import sys; sys.exit(0 if float('$s2') >= float('$e1') else 1)" && echo "$first" | grep -q 'length 6 min' && c2=1
res C2 $c2 "2 reads, first (6 min) ended at $e1, second started at $s2"
c3=0; echo "$L" | grep -q 'Test.Event.FRENCH.short.mkv: ≈ .*·°· (pulsing)' && echo "$L" | grep 'card Test.Event.FRENCH.short.mkv' | tail -1 | grep -q ': 2m |' && ! echo "$T" | grep -q '·°·' && c3=1
res C3 $c3 "short card pulsed while waiting, steady 2m after"
# what each card last drew, from its debug line "card <name>: <time> | <flags  ·  Mbps>" (uiautomator escapes flag emoji)
last() { echo "$L" | grep "card $1: " | tail -1 | sed 's/.*| //'; }
FL=$(last Test.Event.long.mkv); FS=$(last Test.Event.FRENCH.short.mkv); FT=$(last Test.Event.Flags.1080p.mkv)
c4=0; echo "$FL" | grep -q '^🇫🇷 🇬🇧\( \|$\)' && c4=1
res C4 $c4 "long card: $FL"
c5=0; echo "$FS" | grep -qE '^🇫🇷( |$)' && ! echo "$FS" | grep -q '🇬🇧' && c5=1
res C5 $c5 "short card: $FS"
c6=0; echo "$FT" | grep -q '^🇬🇧 🇮🇹\( \|$\)' && c6=1
res C6 $c6 "swarmio card: $FT"
$A shell am force-stop $PKG
exit $R
