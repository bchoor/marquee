#!/usr/bin/env bash
# The provider on each source (Bikram, 2026-11-30: the provider matters, the add-on is only the way in), the six agreed
# checks, under 2 minutes. Stand-ins (debug hook testProviders): one 4K release on Real-cachesvc (from swarmio and from
# aggsrc) and on clouddl (swarmio [C2+]), an searchsrc++ file, an streammount file (it names only dlfileHydra2) and, with
# "1", a Jellyfin copy. Cards are read from the screen (uiautomator), the From chips and Stats From from the log (MarqueeProvider).
#  C1 the cards read RD and TB (Bikram, 2026-11-30: short, as swarmio tags them); no card names an add-on (swarmIO, aggsrc, searchsrc++, streammount)
#  C2 the Real-cachesvc copy marked DOWN: its card shows DOWN, the clouddl card (same hash) does not
#  C3 the Real-cachesvc file from swarmio and aggsrc is one card (4 cards in all)
#  C4 From chips Jellyfin|Real-cachesvc|clouddl|searchsrc|feednet; with clouddl ticked, only clouddl cards are listed
#  C5 the clouddl source playing: Stats for nerds From reads clouddl
#  C6 the searchsrc++ card reads searchsrc, the streammount card feednet
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
RD=0123456789abcdef0123456789abcdef01234567/0@Real-cachesvc
mkdir -p "$OUT"
WORK=$(mktemp -d)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=30 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -movflags +faststart "$WORK/film.mp4"
(cd "$WORK" && exec python3 -m http.server 8096 >/dev/null 2>&1) &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
log() { $A logcat -d -s MarqueeProvider:I | grep MarqueeProvider; }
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

# C1, C2, C3, C6: no Jellyfin copy, the Real-cachesvc copy marked DOWN
stop; home --es testProviders 2 --es testPick "''" --es testDead "$RD"; title
c=$(cards); echo "$c" > "$OUT/cards.txt"
$A shell screencap -p /sdcard/p1.png; $A pull /sdcard/p1.png "$OUT/p1-cards.png" >/dev/null
rd=$(echo "$c" | grep -c '|RD$'); tb=$(echo "$c" | grep -c '|TB$'); n=$(echo "$c" | grep -c ' :: ')
ad=$(echo "$c" | grep -cE '(::|\|) ?(swarmIO|aggsrc|searchsrc\+\+|streammount)(\||$)')
if [ "$rd" = 1 ] && [ "$tb" = 1 ] && [ "$ad" = 0 ]; then res C1 1 "RD $rd, TB $tb, add-on chips $ad"; else res C1 0 "RD $rd, TB $tb, add-on chips $ad: $c"; fi
rdd=$(echo "$c" | grep '|RD$' | grep -c '|DOWN|'); tbd=$(echo "$c" | grep '|TB$' | grep -c '|DOWN|')
if [ "$rdd" = 1 ] && [ "$tbd" = 0 ] && [ "$tb" = 1 ]; then res C2 1 "Real-cachesvc DOWN, clouddl not"; else res C2 0 "Real-cachesvc DOWN $rdd, clouddl DOWN $tbd"; fi
if [ "$rd" = 1 ] && [ "$n" = 4 ]; then res C3 1 "one Real-cachesvc card, $n cards ($(log | grep -o 'keys: .*' | tail -1))"; else res C3 0 "Real-cachesvc cards $rd, $n cards"; fi
en=$(echo "$c" | grep -c '|searchsrc$'); us=$(echo "$c" | grep -c '|feednet$')
if [ "$en" = 1 ] && [ "$us" = 1 ]; then res C6 1 "searchsrc $en, feednet $us"; else res C6 0 "searchsrc $en, feednet $us"; fi

# C4: with the Jellyfin copy, then clouddl ticked
stop; home --es testProviders 1 --es testPick "clouddl"; title
f=$(log | grep -o 'from: .*' | tail -1); c=$(cards)
others=$(echo "$c" | grep ' :: ' | grep -vc '|TB$'); tb=$(echo "$c" | grep -c '|TB$')
$A shell screencap -p /sdcard/p2.png; $A pull /sdcard/p2.png "$OUT/p2-clouddl-ticked.png" >/dev/null
if [ "$f" = "from: Jellyfin|Real-cachesvc|clouddl|searchsrc|feednet" ] && [ "$tb" -ge 1 ] && [ "$others" = 0 ]; then res C4 1 "$f; clouddl ticked: $tb clouddl card, $others others"; else res C4 0 "'$f'; clouddl ticked: $tb clouddl, $others others"; fi

# C5: clouddl ticked, the title plays its pick (the clouddl source)
stop; home --es testProviders 2 --es testPick "clouddl" --es testTitle play; sleep 5
s=$(log | grep -o 'stats from=.*' | tail -1)
if [ "$s" = "stats from=clouddl" ]; then res C5 1 "$s"; else res C5 0 "'$s'"; fi

stop; home --es testProviders "''" --es testPick "''"
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
