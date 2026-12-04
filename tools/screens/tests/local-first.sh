#!/usr/bin/env bash
# Library sources first (Bikram, 2026-12-04: "all local stuff should show all the way at the top, regardless of
# resolution and whatnot"). Locked: run it on every PR that touches source ranking (Rank.kt, the Sources list).
# Stand-ins (debug hook testProviders): a 4K DV release on Real-Debrid and on TorBox (cached), an Easynews++ 1080p,
# an altmount 1080p, and a Jellyfin copy: "1" 1080p, "3" 720p. Cards are read from the screen (uiautomator).
#  C1 Jellyfin 1080p against TorBox 4K DV: the first source card is the Jellyfin copy (IN YOUR LIBRARY)
#  C2 Jellyfin 720p against 4K and 1080p: the first source card is still the Jellyfin copy
#  C3 C1's setup: WILL PLAY is on that first card
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
mkdir -p "$OUT"
WORK=$(mktemp -d)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=30 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -movflags +faststart "$WORK/film.mp4"
(cd "$WORK" && exec python3 -m http.server 8096 >/dev/null 2>&1) &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
home() { $A shell am start -n $HOME_ACT "$@" >/dev/null; sleep 2; }
title() { $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 3; }
# one line per source card, top to bottom: "<card description> :: <every text in it>"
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

# C1, C3: Jellyfin 1080p
stop; home --es testProviders 1 --es testPick "''"; title
c=$(cards); echo "$c" > "$OUT/c1-cards.txt"; first=$(echo "$c" | head -1)
$A shell screencap -p /sdcard/l1.png; $A pull /sdcard/l1.png "$OUT/c1-jellyfin-1080p.png" >/dev/null
case "$first" in *"IN YOUR LIBRARY"*) res C1 1 "first card: $first";; *) res C1 0 "first card: $first";; esac
case "$first" in *"IN YOUR LIBRARY"*"WILL PLAY"*|*"WILL PLAY"*"IN YOUR LIBRARY"*) res C3 1 "first card: $first";; *) res C3 0 "WILL PLAY on: $(echo "$c" | grep 'WILL PLAY')";; esac

# C2: Jellyfin 720p
stop; home --es testProviders 3 --es testPick "''"; title
c=$(cards); echo "$c" > "$OUT/c2-cards.txt"; first=$(echo "$c" | head -1)
$A shell screencap -p /sdcard/l2.png; $A pull /sdcard/l2.png "$OUT/c2-jellyfin-720p.png" >/dev/null
case "$first" in 720p*"IN YOUR LIBRARY"*) res C2 1 "first card: $first";; *) res C2 0 "first card: $first";; esac

home --es testProviders "''"
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
