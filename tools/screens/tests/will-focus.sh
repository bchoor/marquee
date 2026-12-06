#!/usr/bin/env bash
# Sources list: late sources never move the remote off WILL PLAY (2026-12-03 regression on 0.2.58).
# Stand-in add-ons (debug hook testAddons): AIOStreams answers at once, Torrentio 6 s later with a 4K source.
#  W1 remote on the WILL PLAY card when Torrentio answers: it is on the WILL PLAY card after, and that card is on screen
#  W2 remote moved down to another card first: it stays on that card (the remote is never pulled back)
#  W4 list scrolled down first (extra stand-in cards), remote then back on the left side: after Torrentio answers the list is at its top (first=0) with WILL PLAY on Torrentio's 4K
#  W3 remote left on Play while Torrentio answers: the list stays at its top; Down then lands on Torrentio's 4K (WILL PLAY, top card)
# Prints PASS/FAIL per check. Under 2 minutes.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
mkdir -p "$OUT"
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
log() { $A logcat -d -s MarqueeOrder:D | grep MarqueeOrder | sed "s/@[A-Za-z0-9+]*//g"; }
key() { $A shell input keyevent "$1"; sleep 0.4; }
focused() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'focused="true"' | head -1; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
title() { $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 1.5; }
last() { log | grep 'focus was=' | tail -1; }

# the stand-in add-ons on
stop; $A shell am start -n $HOME_ACT --ez testAddons true >/dev/null; sleep 2

# W1: Down from Play lands on the WILL PLAY card; Torrentio answers 6 s in
stop; title; key 20; sleep 6.5
l=$(last); now=$(echo "$l" | sed -n 's/.*focus was=[^ ]* now=\([^ ]*\).*/\1/p'); will=$(echo "$l" | sed -n 's/.* will was=[^ ]* now=\([^ ]*\).*/\1/p')
f=$(focused); b=$(echo "$f" | grep -o 'bounds="[^"]*"')
$A shell screencap -p /sdcard/w1.png; $A pull /sdcard/w1.png "$OUT/w1-will-focus.png" >/dev/null
if [ -n "$now" ] && [ "$now" = "$will" ] && echo "$f" | grep -q 'WILL PLAY\|content-desc=".*Torrentio' && [ -n "$b" ]; then res W1 1 "$l; $b"
elif [ -n "$now" ] && [ "$now" = "$will" ] && [ -n "$b" ]; then res W1 1 "$l; $b"
else res W1 0 "'$l'; '$b'"; fi

# W2: Down, Down: the remote is on the second card when Torrentio answers
stop; title; key 20; key 20; sleep 6.5
l=$(log | grep 'focus was=' | grep -v 'focus was=null' | tail -1)
case "$l" in *"focus was=aio.1080p.mkv now=aio.1080p.mkv"*) res W2 1 "$l";; *) res W2 0 "'$l'";; esac

# W3: no key until Torrentio has answered, then Down
stop; title; sleep 6.5; key 20; sleep 0.5
f=$(focused); d=$(echo "$f" | grep -o 'content-desc="[^"]*"'); w=$(log | grep -o 'will was=[^ ]* now=[^ ]*' | tail -1 | sed 's/.* now=//')
$A shell screencap -p /sdcard/w3.png; $A pull /sdcard/w3.png "$OUT/w3-top-after-play.png" >/dev/null
case "$d|$w" in *Torrentio*'|torrentio.2160p.mkv') res W3 1 "$d, will $w";; *) res W3 0 "'$d', will '$w'";; esac

# W4: more cards, scroll down, Left off the list, then Torrentio answers
$A shell am start -n $HOME_ACT --ez testAddons true --ez testAddonsMany true >/dev/null; sleep 2
stop; title; for i in 1 2 3 4 5 6 7; do key 20; done; key 21; sleep 6
l=$(log | grep 'now=torrentio.2160p.mkv' | tail -1)
$A shell screencap -p /sdcard/w4.png; $A pull /sdcard/w4.png "$OUT/w4-top-after-scroll.png" >/dev/null
case "$l" in *"focus was=null"*"top was=false first=0"*) res W4 1 "$l";; *) res W4 0 "'$l'";; esac

$A shell am start -n $HOME_ACT --ez testAddons false --ez testAddonsMany false >/dev/null
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
exit $fail
