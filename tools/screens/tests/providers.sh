#!/usr/bin/env bash
# The add-on on each source (Bikram, 2026-12-09: the app sees only add-ons), five checks, under 2 minutes. Stand-ins
# (debug hook testProviders): one 4K release from add-on A (with a hash) and from add-on B, two 1080p files from add-on C
# and, with "1", a Jellyfin copy. Cards are read from the screen (uiautomator), the From chips and Stats From from the log (MarqueeProvider).
#  C1 one card per file (Bikram, 2026-12-09): the 4K file from A and B is one card, ADD-ON B (its copy is instant); C twice
#  C2 add-on B's copy marked DOWN: the 4K card falls back to add-on A's copy and does not show DOWN
#  C3 three cards in all
#  C4 From chips Jellyfin|Add-on B|Add-on C (from the cards listed); with Add-on B ticked, only its cards are listed
#  C5 add-on B's source playing: Stats for nerds From reads Add-on B
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
DEAD="Film.2160p.WEB-DL.DV.mkv@Add-on B"
mkdir -p "$OUT"
WORK=$(mktemp -d)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=30 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -movflags +faststart "$WORK/film.mp4"
(cd "$WORK" && exec python3 -m http.server 8096 >/dev/null 2>&1) &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
log() { $A logcat -d -s MarqueeProvider:D | grep MarqueeProvider; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
home() { $A shell am start -n $HOME_ACT "$@" >/dev/null; sleep 2; }
title() { $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 3; }
# one line per source card on screen: "<card description> :: <every text in it>"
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

# C1, C3: no Jellyfin copy, nothing DOWN
stop; home --es testProviders 2 --es testPick "''"; title
c=$(cards); echo "$c" > "$OUT/cards.txt"
$A shell screencap -p /sdcard/p1.png; $A pull /sdcard/p1.png "$OUT/p1-cards.png" >/dev/null
ca=$(echo "$c" | grep -c '|ADD-ON A$'); cb=$(echo "$c" | grep -c '|ADD-ON B$'); cc=$(echo "$c" | grep -c '|ADD-ON C$'); n=$(echo "$c" | grep -c ' :: ')
if [ "$ca" = 0 ] && [ "$cb" = 1 ] && [ "$cc" = 2 ]; then res C1 1 "A $ca, B $cb, C $cc"; else res C1 0 "A $ca, B $cb, C $cc: $c"; fi
if [ "$n" = 3 ]; then res C3 1 "$n cards ($(log | grep -o 'keys: .*' | tail -1))"; else res C3 0 "$n cards"; fi
# C2: add-on B's copy marked DOWN
stop; home --es testProviders 2 --es testPick "''" --es testDead "'$DEAD'"; title
c=$(cards); echo "$c" > "$OUT/cards-dead.txt"
ca=$(echo "$c" | grep -c '|ADD-ON A$'); cb=$(echo "$c" | grep -c '|ADD-ON B$'); dn=$(echo "$c" | grep -c '|DOWN|')
if [ "$ca" = 1 ] && [ "$cb" = 0 ] && [ "$dn" = 0 ]; then res C2 1 "4K card is add-on A's copy, none DOWN"; else res C2 0 "A $ca, B $cb, DOWN $dn: $c"; fi

# C4: with the Jellyfin copy, then Add-on B ticked
stop; home --es testProviders 1 --es testPick "'Add-on B'"; title
f=$(log | grep -o 'from: .*' | tail -1); c=$(cards)
others=$(echo "$c" | grep ' :: ' | grep -vc '|ADD-ON B$'); cb=$(echo "$c" | grep -c '|ADD-ON B$')
$A shell screencap -p /sdcard/p2.png; $A pull /sdcard/p2.png "$OUT/p2-addon-b-ticked.png" >/dev/null
if [ "$f" = "from: Jellyfin|Add-on B|Add-on C" ] && [ "$cb" -ge 1 ] && [ "$others" = 0 ]; then res C4 1 "$f; Add-on B ticked: $cb card, $others others"; else res C4 0 "'$f'; Add-on B ticked: $cb card, $others others"; fi

# C5: Add-on B ticked, the title plays its pick (add-on B's source)
stop; home --es testProviders 2 --es testPick "'Add-on B'" --es testPickTitle tt0903747 --es testTitle play; sleep 5
s=$(log | grep -o 'stats from=.*' | tail -1)
if [ "$s" = "stats from=Add-on B" ]; then res C5 1 "$s"; else res C5 0 "'$s'"; fi

stop; home --es testProviders "''" --es testPick "''"
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
