#!/usr/bin/env bash
# Same-named files of different sizes from one add-on: one WILL PLAY, on the file that plays, under 2 minutes.
# Stand-ins (debug hook testProviders "twins"): add-on C's Film.1080p.WEB.mkv at 9 GB and at 5 GB, on two links, so the
# file server's log says which one played. A made-up id, so no real running time changes their order.
#  T1 both files listed, exactly one marked WILL PLAY
#  T2 Play asks for the marked file
#  T3 the other one picked by hand: it alone is marked, and Play asks for it
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
mkdir -p "$OUT"
WORK=$(mktemp -d)
# the test film padded past the player's "too small for a film" size
python3 -I -c 'import struct,sys; n=4<<20; d=open(sys.argv[1],"rb").read()+struct.pack(">I4s",n,b"free")+bytes(n-8); [open(sys.argv[2]+f,"wb").write(d) for f in ("/big.mp4","/small.mp4")]' "$(dirname "$0")/stats-film.mp4" "$WORK"
python3 -I -m http.server 8197 --directory "$WORK" >>"$WORK/http.log" 2>&1 </dev/null &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
key() { $A shell input keyevent "$1" </dev/null; sleep "${2:-0.8}"; }
title() { $A shell am force-stop $PKG; $A shell am start -n $PKG/$PKG.marquee.TitleActivity --es id tt9999999 --es type movie --es name "'Test film'" >/dev/null; sleep 9; }
# the sizes of the cards marked WILL PLAY, then how many cards there are
marked() {
  $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$WORK/u.xml" >/dev/null 2>&1
  python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
cards = [[m.get("text") for m in n.iter("node")] for n in ET.parse(sys.argv[1]).iter("node") if re.match(r"^(4K|\d+p|\?) ", n.get("content-desc", ""))]
print(",".join(t for c in cards if "WILL PLAY" in c for t in c if t.endswith(" GB")), len(cards))
' "$WORK/u.xml"
}
# press OK and say which files were asked for
played() { : > "$WORK/http.log"; key 23 7; grep -ao 'GET /[a-z]*\.mp4' "$WORK/http.log" | sort -u | sed 's|GET /||' | tr '\n' ' '; }
file_of() { case "$1" in "9.0 GB") echo "big.mp4 " ;; "5.0 GB") echo "small.mp4 " ;; esac; }

$A shell am start -n $PKG/$PKG.marquee.HomeActivity --es testProviders twins >/dev/null; sleep 4
title; key 20 2
$A exec-out screencap -p > "$OUT/t1-cards.png"
read -r first cards <<<"$(marked | sed 's/ GB/_GB/g')"; first=${first//_/ }
if [ "$cards" = 2 ] && [ -n "$(file_of "$first")" ]; then res T1 1 "2 cards, WILL PLAY on $first"; else res T1 0 "$cards cards, marked '$first'"; fi
title; got=$(played)
if [ -n "$got" ] && [ "$got" = "$(file_of "$first")" ]; then res T2 1 "Play asked for $got"; else res T2 0 "marked $first, asked for '$got'"; fi
# Sources tab, first card, second card
title; key 20 2; key 20; key 20; picked=$(played)
title; key 20 2
$A exec-out screencap -p > "$OUT/t3-picked.png"
read -r now _ <<<"$(marked | sed 's/ GB/_GB/g')"; now=${now//_/ }
title; got=$(played)
if [ "$picked" != "$(file_of "$first")" ] && [ "$picked" = "$got" ] && [ "$got" = "$(file_of "$now")" ]; then res T3 1 "picked $picked, WILL PLAY on $now, Play asked for $got"; else res T3 0 "picked '$picked', marked '$now', asked for '$got'"; fi
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
exit $fail
