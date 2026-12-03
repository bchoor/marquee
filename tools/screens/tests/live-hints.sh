#!/usr/bin/env bash
# Down-row hint and Info on/off (Bikram, 2026-12-03 1:46 PM PT). One run, under 2 minutes. Stand-in only (local
# playlist, test film, small guide; same seed as live-redesign.sh). Criteria:
#  D1 Down row: no player-menu words (Menu, pause, back to live, audio, subtitles)
#  D2 Down row hint: cards "OK Tune · Hold OK Favorite · ▲ Buttons · ▼ Player · Back Close"; buttons "OK Open · ▼ Channels · ▲ Close"
#     (no cards: "OK Open · ▼ Player · ▲ Close")
#  D3 Info button: filled while the Info panel is open, outline while shut (log + screenshots d3-on, d3-off)
#  D7 Recent empty: Down on each button (Recent, Favorites, TV guide, Clear) opens the player menu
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

# D1 / D2: Down opens the row on the cards
$A logcat -c
key 20; sleep 0.8; dump d1-down-cards
bad=""; for w in Menu menu pause "back to live" audio subtitles; do texts | grep -qi -- "$w" && bad="$bad [$w]"; done
[ -z "$bad" ] && has Recent && res D1 1 "Down row shows no player-menu words" || res D1 0 "found$bad; $(texts | tr '\n' '|')"
hc=$(elog | grep -o 'down row hint .*' | tail -1)
key 19; sleep 0.6; dump d2-down-buttons
hb=$(elog | grep -o 'down row hint .*' | tail -1)
[ "$hc" = "down row hint OK Tune · Hold OK Favorite · ▲ Buttons · ▼ Player · BACK Close" ] && [ "$hb" = "down row hint OK Open · ▼ Channels · ▲ Close" ] && has Open && has Channels \
  && res D2 1 "cards: '${hc#down row hint }'; buttons: '${hb#down row hint }'" || res D2 0 "cards '$hc'; buttons '$hb'"
key 19; sleep 0.5

# D3: OK opens the controls with Info open (filled icon); Back shuts them; Down, Down (the player menu) shows them with Info shut (outline)
$A logcat -c
key 23; sleep 1.5; $A exec-out screencap -p > "$OUT/d3-on.png"
C=$(elog | grep -o 'controls 1 s on: .*' | tail -1); echo "  $C"
key 4; sleep 0.6; off=$(elog | grep -o 'info button [a-z]*' | tail -1)
key 20; sleep 0.6; key 20; sleep 1; $A exec-out screencap -p > "$OUT/d3-off.png"
echo "$C" | grep -q 'info button on' && [ "$off" = "info button off" ] && res D3 1 "Info open: button on (filled); shut: button off (outline); screenshots d3-on, d3-off" || res D3 0 "open '$C'; shut '$off'"

# D7: clear Recent (Down, Up to the buttons, Right x3 to Clear, OK, YES), then Down on each button
key 4; sleep 0.6; key 20; sleep 0.6; key 19; sleep 0.3; key 22 22 22; sleep 0.3; key 23; sleep 1
key 22 22; sleep 0.3; key 23; sleep 1   # YES (right of NO)
$A logcat -c
he=$(elog | grep -o 'down row hint .*' | tail -1); dump d7-empty
key 20; sleep 1                        # on Clear
for i in 0 1 2; do key 4; sleep 0.6; key 20; sleep 0.6; [ $i -gt 0 ] && { for j in $(seq $i); do key 22; done; sleep 0.3; }; key 20; sleep 1; done
he=${he:-$(elog | grep -o 'down row hint .*' | head -1)}
m=$(elog | grep -o 'down row to player menu from button .*' | sed 's/.*from button //' | sort | tr '\n' ',')
[ "$m" = "Clear,Favorites,Recent,TV guide," ] && [ "$he" = "down row hint OK Open · ▼ Player · ▲ Close" ] && res D7 1 "Recent empty: Down opened the player menu from Recent, Favorites, TV guide, Clear; hint '${he#down row hint }'" || res D7 0 "menu from '$m'; hint '$he'"

[ $fail = 1 ] && $A logcat -d -b crash | tail -20
echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
