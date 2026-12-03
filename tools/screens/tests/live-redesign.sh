#!/usr/bin/env bash
# Live TV redesign (Bikram, 2026-12-03; approved mockups marquee/live-tv-redesign/mockups.md v1.2). One run, under 2 minutes.
# Stand-in only: a local server with a playlist of our own group (US News, 9 channels) plus "Pluto TV / Reality",
# "Pluto TV / Movies" and "Roku / News", a test film and a small guide. Read from uiautomator dumps, the debug log
# (tag MarqueeLive) and the app's SQLite store (databases/marquee.db via tools/screens/store.py). Criteria (criteria.md):
#  C1  Right: the right pane lists PLAYLISTS (Our playlist, Pluto TV, Roku, + Add playlist), GUIDE, SETTINGS; the old items are gone
#  C2  OK on Pluto TV turns it off: its playlist leaves the groups panel; kept in the store (live_playlists); turned on again
#  C3  OK on TV guide refreshes the guide
#  C4  Always show subtitles: Off by default, OK turns it on, kept in the store (live_option always_subs)
#  C5  groups panel: TV guide, Favorites, Recent, then playlists; only the playing channel's playlist open; OK on Pluto TV opens it and shuts ours
#  C6  Pluto TV's own groups with their counts (Reality 2, Movies 2)
#  C7  TV guide at the top of the groups panel opens the guide
#  C11 long OK while watching: favourite on (log + Favorites count), long OK again: off
#  C8  Down: buttons Recent, Favorites, TV guide, Clear; 8 cards; Right x7 moves the strip so the focused card is shown
#  C9  Favorites button shows the favourites in the same row
#  C10 Clear asks; Yes empties Recent
#  C15 single OK while watching shows the info card: the controls with Info open (Bikram, 9:51 AM PT)
#  C12 player menu in Live TV: a LIVE button, no -10 s / +10 s
#  C14 Info in Live TV: the overlay shows the channel and its programme
#  C18 player buttons are 40 dp (Bikram's card: smaller)
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$WORK/test.mp4"
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
BASE="http://10.0.2.2:8096"
{ echo "#EXTM3U"
  for n in 1 2 3 4 5 6 7 8 9; do echo "#EXTINF:-1 tvg-id=\"c$n\" tvg-logo=\"$BASE/logo.png\" group-title=\"US News\",Channel $n"; echo "$BASE/test.mp4"; done
  for n in 1 2; do echo "#EXTINF:-1 tvg-id=\"pr$n\" group-title=\"Pluto TV / Reality\",Reality $n"; echo "$BASE/test.mp4"; done
  for n in 1 2; do echo "#EXTINF:-1 tvg-id=\"pm$n\" group-title=\"Pluto TV / Movies\",Movies $n"; echo "$BASE/test.mp4"; done
  echo "#EXTINF:-1 tvg-id=\"rn1\" group-title=\"Roku / News\",Roku News 1"; echo "$BASE/test.mp4"
} > "$WORK/playlist.m3u"
S=$(date -u -d '-30 min' +%Y%m%d%H%M%S); E=$(date -u -d '+90 min' +%Y%m%d%H%M%S)
printf '<?xml version="1.0"?><tv><programme start="%s +0000" stop="%s +0000" channel="c3"><title>Stand-in News Hour</title><sub-title>Top stories</sub-title></programme></tv>' "$S" "$E" | gzip > "$WORK/epg.xml.gz"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; echo "  front: $($A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1); log: $(elog | tail -4 | tr '\n' ';')"; fi; echo "$r" | tee -a "$OUT/result.txt"; }
elog() { $A logcat -d -s MarqueeLive:I | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
key() { $A shell input keyevent "$@"; }
dump() { $A shell rm -f /sdcard/u.xml; local m; m=$($A shell uiautomator dump /sdcard/u.xml 2>&1); echo "$m" | grep -q 'dumped to' || echo "  dump $1: $m"; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }
# the texts on screen, one a line
texts() { grep -o 'text="[^"]*"' "$WORK/u.xml" | sed 's/^text="//; s/"$//' | grep -v '^$'; }
has() { texts | grep -qxF -- "$1"; }
sql() { sleep 0.3; $A exec-out run-as $PKG cat databases/marquee.db > "$WORK/marquee.db" 2>/dev/null; python3 -I tools/screens/store.py "$WORK/marquee.db" sql "$1"; }
# taps the view whose text or content-desc is exactly $1
tap() { local b; b=$(grep -o "<node [^>]*\(text\|content-desc\)=\"$1\"[^>]*>" "$WORK/u.xml" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | tr '\n' ' ')
  set -- $b; [ $# -eq 4 ] && $A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); }

$A shell am force-stop $PKG
$A shell "run-as $PKG rm -f files/live-playlist.m3u files/live-epg.xml.gz"
$A logcat -c
$A shell am start -n $HOME_ACT --es testLive "$BASE" --ez testLiveOpen true --es testLiveRecent "'US News|c3,US News|c1,US News|c2,US News|c4,US News|c5,US News|c6,US News|c7,US News|c8,US News|c9'" >/dev/null
waitlog "live first frame" 15 >/dev/null
sleep 2
echo "ready in $(( $(date +%s) - T0 )) s"

# C1 / C4 (default): the right pane
key 4 4; sleep 0.5; key 22; sleep 0.8; dump c1-right
miss=""; for t in PLAYLISTS "Our playlist" "Pluto TV" Roku "+ Add playlist" GUIDE "TV guide" SETTINGS "Always show subtitles"; do has "$t" || miss="$miss [$t]"; done
old=""; for t in "Leave Live TV" "Player menu" "Recent channels" Channels Groups; do has "$t" && old="$old [$t]"; done
[ -z "$miss$old" ] && res C1 1 "right pane: playlists, guide, settings; old items gone" || res C1 0 "missing$miss; still there$old"
subs_off=$(texts | grep -A1 -xF "On every channel" | tail -1)

# C2: Pluto TV off (Down, OK), then the groups panel
key 20; sleep 0.3; key 23; sleep 0.8
p=$(sql "SELECT name FROM live_playlists WHERE off = 1")
key 4; sleep 0.4; key 21; sleep 0.8; key 21; sleep 0.8; dump c2-groups-off
if [ "$p" = "Pluto TV" ] && ! texts | grep -q "PLUTO TV" && texts | grep -q "ROKU"; then res C2 1 "Pluto TV off (store live_playlists off: $p): gone from the groups panel, Roku still there"; else res C2 0 "live_off='$p'; groups: $(texts | tr '\n' '|')"; fi
# on again
key 4; sleep 0.3; key 4; sleep 0.3; key 22; sleep 0.6; key 20; sleep 0.3; key 23; sleep 0.6
[ -z "$(sql "SELECT name FROM live_playlists WHERE off = 1")" ] || echo "note: Pluto TV not back on"

# C3: TV guide refresh (rows: Our, Pluto, Roku, + Add, TV guide)
$A logcat -c
key 20 20 20; sleep 0.3; key 23
waitlog "guide refreshed" 8 >/dev/null
g=$(elog | grep -o 'guide refreshed: [a-z]*' | tail -1)
[ "$g" = "guide refreshed: true" ] && res C3 1 "OK on TV guide downloaded the guide again" || res C3 0 "log: '${g:-none}'"

# C4: Always show subtitles (next row): Off by default, OK turns it on
key 20; sleep 0.3; key 23; sleep 0.6
v=$(sql "SELECT value FROM live_option WHERE key = 'always_subs'")
dump c4-subs-on
[ "$subs_off" = OFF ] && [ "$v" = 1 ] && has ON && res C4 1 "Off by default; OK turned it on (store always_subs=1)" || res C4 0 "default '$subs_off', prefs '$v'"

# C5 / C6: groups panel; the playing channel (Channel 3) is ours, so ours is open; Down to Pluto TV, OK
key 4; sleep 0.4; key 21; sleep 0.8; key 21; sleep 0.8; dump c5-groups
first=$(texts | head -4 | tr '\n' '|')
ok5=0; texts | grep -q "▼  OUR PLAYLIST" && texts | grep -q "▶  PLUTO TV" && has "US News" && ! has Reality && ok5=1
key 20; sleep 0.4; key 23; sleep 0.8; dump c5-pluto-open
if [ $ok5 = 1 ] && texts | grep -q "▶  OUR PLAYLIST" && texts | grep -q "▼  PLUTO TV" && has Reality && has Movies && [ "$(texts | grep -A1 -xF '▶  OUR PLAYLIST' | tail -1)" != "US News" ]; then res C5 1 "ours open with US News; OK on Pluto TV opened it and shut ours (top: $first)"; else res C5 0 "before ok=$ok5; now: $(texts | tr '\n' '|')"; fi
r=$(texts | grep -A1 -xF Reality | tail -1); m=$(texts | grep -A1 -xF Movies | tail -1)
[ "$r" = 2 ] && [ "$m" = 2 ] && res C6 1 "Pluto TV's own groups: Reality $r, Movies $m" || res C6 0 "Reality '$r', Movies '$m'"

# C7: Up to the top row (TV guide), OK
key 19 19 19 19; sleep 0.4; key 23; sleep 0.8; dump c7-guide
texts | grep -q "^TV guide · " && res C7 1 "the TV guide button opened the guide ($(texts | grep '^TV guide · ' | head -1))" || res C7 0 "$(texts | head -5 | tr '\n' '|')"
key 4; sleep 0.5

# C11: long OK while watching Channel 3, then again
$A logcat -c
key --longpress 23; sleep 1.2
f1=$(elog | grep -o 'favorite US News|c3 [a-z]*' | tail -1); p1=$(sql "SELECT channel FROM live_fav")
key --longpress 23; sleep 1.2
f2=$(elog | grep -o 'favorite US News|c3 [a-z]*' | tail -1); p2=$(sql "SELECT channel FROM live_fav")
[ "$f1" = "favorite US News|c3 true" ] && [ "$p1" = "US News|c3" ] && [ "$f2" = "favorite US News|c3 false" ] && [ -z "$p2" ] && res C11 1 "long OK: on ($p1), long OK again: off" || res C11 0 "'$f1' '$p1' / '$f2' '$p2'"
key --longpress 23; sleep 1   # a favourite again, for C9

# C8: Down, the row; Right x7
$A logcat -c
key 4 4 2>/dev/null; sleep 0.3; key 20; sleep 0.8; dump c8-down
b=""; for t in Recent Favorites "TV guide" Clear; do has "$t" || b="$b [$t]"; done
key 22 22 22 22 22 22 22; sleep 0.8; dump c8-down-right7
L=$(elog | grep 'down row tab 0' | tail -1)
at=$(echo "$L" | grep -o 'at [0-9]*' | grep -o '[0-9]*'); sh=$(echo "$L" | grep -o 'shown [0-9]*-[0-9]*'); a=${sh#shown }; lo=${a%-*}; hi=${a#*-}
[ -z "$b" ] && [ "${at:-x}" = 7 ] && [ "${lo:-0}" -gt 0 ] && [ "$at" -le "$hi" ] && res C8 1 "buttons there; card 8 of 8 focused, strip moved ($sh)" || res C8 0 "missing$b; $L"

# C9: Up to the buttons, Right to Favorites, OK
key 19; sleep 0.3; key 22; sleep 0.3; key 23; sleep 0.6; dump c9-fav
L=$(elog | grep 'down row tab 1' | tail -1)
echo "$L" | grep -q 'cards 1 ' && has "Channel 3 ★" && res C9 1 "Favorites in the same row: $L" || res C9 0 "$L"

# C10: back to Recent, Up, Right x3 to Clear, OK, Yes
key 19; sleep 0.3; key 21; sleep 0.2; key 23; sleep 0.5; key 19; sleep 0.3; key 22 22 22; sleep 0.3; key 23; sleep 1; dump c10-ask
asked=0; has "Clear recent channels?" && asked=1
key 22 22; sleep 0.3; key 23; sleep 0.8   # YES (right of NO) with the remote, as on the TV (a tap would leave touch mode on)
rc=$(sql "SELECT channel FROM live_recent")
[ $asked = 1 ] && [ -z "$rc" ] && elog | grep -q "recent cleared" && res C10 1 "asked, Yes cleared the recent channels" || res C10 0 "asked=$asked recent='$rc'"

# C15 / C12 / C14: single OK while watching shows the info card, the controls with Info open (Back closes the row first)
key 4; sleep 0.6; key 23; sleep 1.5; dump c12-controls
# what the controls show 1 s after OK, from the app's debug log (uiautomator reads nothing over the live picture);
# the screenshot c12-controls.png shows the same screen
echo "  dump nodes: $(grep -c '<node' "$WORK/u.xml")"
C=$(elog | grep -o 'controls 1 s on: .*' | tail -1); echo "  $C"
title=$(echo "$C" | sed -n "s/.*info title '\([^']*\)'.*/\1/p"); line=$(echo "$C" | sed -n "s/.* line '\([^']*\)'.*/\1/p"); desc=$(echo "$C" | sed -n "s/.* desc '\([^']*\)'.*/\1/p")
echo "$C" | grep -q 'visible true' && [ -n "$title" ] && res C15 1 "OK while watching: controls up with Info open ($title)" || res C15 0 "after OK: '${C:-no log}'"
echo "$C" | grep -q 'live true' && echo "$C" | grep -q 'ten-second buttons 0' && res C12 1 "LIVE button shown, no -10 s / +10 s" || res C12 0 "'$C'"
# C18: buttons 40 dp
den=$($A shell wm density | grep -o '[0-9]*' | tail -1); want=$(( 40 * den / 160 ))
w=$(echo "$C" | grep -o 'play [0-9]*px' | grep -o '[0-9]*')
[ -n "$w" ] && [ "$w" -ge $(( want - 2 )) ] && [ "$w" -le $(( want + 2 )) ] && res C18 1 "Play button ${w}px = 40 dp at ${den} dpi" || res C18 0 "Play button '${w}'px, 40 dp = ${want}px at ${den} dpi"
# C14: live Info = logo, programme title, times, what's next
case "$title" in "Channel 3 · Stand-in News Hour"*) ok14=1;; *) ok14=0;; esac
[ $ok14 = 1 ] && [ -n "$line$desc" ] && res C14 1 "Info: '$title' / '$line' / '$desc'" || res C14 0 "'$title' / '$line' / '$desc'"

[ $fail = 1 ] && $A logcat -d -b crash | tail -20
echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
# (temporary) the screenshots, small, into the job log for the before/after review page
for f in "$OUT"/*.png; do ffmpeg -loglevel error -y -i "$f" -vf scale=800:-1 -q:v 6 "$WORK/s.jpg" && echo "SHOT $(basename "$f" .png) $(base64 -w0 "$WORK/s.jpg")"; done
exit $fail
