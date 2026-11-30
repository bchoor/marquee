#!/usr/bin/env bash
# The provider on each source (Bikram, 2026-11-30: the provider matters, the add-on is only the way in), the six agreed
# checks, under 2 minutes. Stand-ins (debug hook testProviders): one 4K release on Real-Debrid (from Torrentio and from
# AIOStreams) and on TorBox (Torrentio [TB+]), an Easynews++ file, an altmount file (it names only NZBHydra2) and, with
# "1", a Jellyfin copy. Cards are read from the screen (uiautomator), the From chips and Stats From from the log (MarqueeProvider).
#  C1 the cards read REAL-DEBRID and TORBOX; no card names an add-on (TORRENTIO, AIOSTREAMS, EASYNEWS++, ALTMOUNT)
#  C2 the Real-Debrid copy marked DOWN: its card shows DOWN, the TorBox card (same hash) does not
#  C3 the Real-Debrid file from Torrentio and AIOStreams is one card (4 cards in all)
#  C4 From chips Jellyfin|Real-Debrid|TorBox|Easynews|Usenet; with TorBox ticked, only TorBox cards are listed
#  C5 the TorBox source playing: Stats for nerds From reads TorBox
#  C6 the Easynews++ card reads EASYNEWS, the altmount card USENET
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

# C1, C2, C3, C6: no Jellyfin copy, the Real-Debrid copy marked DOWN
stop; home --es testProviders 2 --es testPick "''" --es testDead "$RD"; title
c=$(cards); echo "$c" > "$OUT/cards.txt"
$A shell screencap -p /sdcard/p1.png; $A pull /sdcard/p1.png "$OUT/p1-cards.png" >/dev/null
rd=$(echo "$c" | grep -c '|REAL-DEBRID$'); tb=$(echo "$c" | grep -c '|TORBOX$'); n=$(echo "$c" | grep -c ' :: ')
ad=$(echo "$c" | grep -cE '(::|\|) ?(TORRENTIO|AIOSTREAMS|EASYNEWS\+\+|ALTMOUNT)(\||$)')
if [ "$rd" = 1 ] && [ "$tb" = 1 ] && [ "$ad" = 0 ]; then res C1 1 "REAL-DEBRID $rd, TORBOX $tb, add-on chips $ad"; else res C1 0 "REAL-DEBRID $rd, TORBOX $tb, add-on chips $ad: $c"; fi
rdd=$(echo "$c" | grep '|REAL-DEBRID$' | grep -c '|DOWN|'); tbd=$(echo "$c" | grep '|TORBOX$' | grep -c '|DOWN|')
if [ "$rdd" = 1 ] && [ "$tbd" = 0 ] && [ "$tb" = 1 ]; then res C2 1 "Real-Debrid DOWN, TorBox not"; else res C2 0 "Real-Debrid DOWN $rdd, TorBox DOWN $tbd"; fi
if [ "$rd" = 1 ] && [ "$n" = 4 ]; then res C3 1 "one Real-Debrid card, $n cards ($(log | grep -o 'keys: .*' | tail -1))"; else res C3 0 "Real-Debrid cards $rd, $n cards"; fi
en=$(echo "$c" | grep -c '|EASYNEWS$'); us=$(echo "$c" | grep -c '|USENET$')
if [ "$en" = 1 ] && [ "$us" = 1 ]; then res C6 1 "EASYNEWS $en, USENET $us"; else res C6 0 "EASYNEWS $en, USENET $us"; fi

# C4: with the Jellyfin copy, then TorBox ticked
stop; home --es testProviders 1 --es testPick "TorBox"; title
f=$(log | grep -o 'from: .*' | tail -1); c=$(cards)
others=$(echo "$c" | grep ' :: ' | grep -vc '|TORBOX$'); tb=$(echo "$c" | grep -c '|TORBOX$')
$A shell screencap -p /sdcard/p2.png; $A pull /sdcard/p2.png "$OUT/p2-torbox-ticked.png" >/dev/null
if [ "$f" = "from: Jellyfin|Real-Debrid|TorBox|Easynews|Usenet" ] && [ "$tb" -ge 1 ] && [ "$others" = 0 ]; then res C4 1 "$f; TorBox ticked: $tb TorBox card, $others others"; else res C4 0 "'$f'; TorBox ticked: $tb TorBox, $others others"; fi

# C5: TorBox ticked, the title plays its pick (the TorBox source)
stop; home --es testProviders 2 --es testPick "TorBox" --es testTitle play; sleep 5
s=$(log | grep -o 'stats from=.*' | tail -1)
if [ "$s" = "stats from=TorBox" ]; then res C5 1 "$s"; else res C5 0 "'$s'"; fi

stop; home --es testProviders "''" --es testPick "''"
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
