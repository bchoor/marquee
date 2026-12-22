#!/usr/bin/env bash
# Scrolling panes and the Info fade (2:00 PM PT). One run, under 2 minutes.
# Stand-in only: a local playlist taller than every pane (14 playlists, 12 groups of ours, 16 channels in US News,
# 12 copies of Channel 1, 12 recent channels), a bright test picture, and a film with 15 subtitle tracks.
# Every pane logs where the remote's row landed (tag MarqueePane: "pane <name> row X of N: top-bottom ..., whole B").
#  S1 right pane: Down past the end and Up past the start; the remote's row is always whole on screen
#  S2 channel list, sources, groups, Down row, TV guide: the same
#  S3 Hold OK menu (25 stand-in rows), Settings (Audio & subtitles), the player's Subtitles panel: the same
#  H7 Info over a bright picture: the dark fade reaches past the controls (log "scrim"), screenshot h7-info.png
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "color=c=white:size=320x180:rate=10:duration=60,noise=alls=24:allf=t" -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$WORK/test.mp4"
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
printf '1\n00:00:01,000 --> 00:00:30,000\nStand-in line\n' > "$WORK/s.srt"
SUBS=""; MAPS="-map 0:v"; for k in $(seq 1 15); do SUBS="$SUBS -i $WORK/s.srt"; MAPS="$MAPS -map $k:s"; done
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=20 $SUBS $MAPS -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -c:s mov_text -movflags +faststart "$WORK/film.mp4"
# pad past the player's 1 MB "too small for a film" floor with an empty mp4 free box
python3 -c "import struct,sys; f=open(sys.argv[1],'ab'); f.write(struct.pack('>I',8+700000)+b'free'+bytes(700000))" "$WORK/film.mp4"
BASE="http://10.0.2.2:8096"
{ echo "#EXTM3U"
  for k in $(seq 1 12); do echo "#EXTINF:-1 tvg-id=\"c1\" tvg-logo=\"$BASE/logo.png\" group-title=\"US News\",Channel 1"; echo "$BASE/test.mp4?copy=$k"; done
  for n in $(seq 2 16); do echo "#EXTINF:-1 tvg-id=\"c$n\" tvg-logo=\"$BASE/logo.png\" group-title=\"US News\",Channel $n"; echo "$BASE/test.mp4"; done
  for n in $(seq -w 1 11); do echo "#EXTINF:-1 tvg-id=\"g$n\" group-title=\"Group $n\",Group channel $n"; echo "$BASE/test.mp4"; done
  for n in $(seq -w 1 13); do echo "#EXTINF:-1 tvg-id=\"p$n\" group-title=\"Playlist $n / News\",Playlist channel $n"; echo "$BASE/test.mp4"; done
} > "$WORK/playlist.m3u"
# guide times from the emulator clock (it can differ from this machine's)
NOW=$($A shell date -u +%s </dev/null | tr -d '\r'); S=$(date -u -d @$((NOW-1800)) +%Y%m%d%H%M%S); E=$(date -u -d @$((NOW+5400)) +%Y%m%d%H%M%S)
printf '<?xml version="1.0"?><tv><programme start="%s +0000" stop="%s +0000" channel="c1"><title>Stand-in News Hour</title><sub-title>Top stories</sub-title><desc>A bright picture behind the Info card.</desc></programme></tv>' "$S" "$E" | gzip > "$WORK/epg.xml.gz"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result.txt"; }
plog() { $A logcat -d -s MarqueePane:D | grep -v '^-'; }
elog() { $A logcat -d -s MarqueeLive:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do $A logcat -d | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
key() { $A shell input keyevent "$@"; }
# n presses of one key in one shell call
keys() { local c=$1 n=$2 s=""; for i in $(seq $n); do s="$s $c"; done; $A shell input keyevent $s; sleep 0.6; }
# one pane's verdict: every row the remote stood on was whole on screen, it reached the last row and the first
pane() { local L N mx mn bad
  L=$(plog | sed -n "s/.*pane $1 row \([0-9]*\) of \([0-9]*\): .*whole \([a-z]*\).*/\1 \2 \3/p")
  [ -z "$L" ] && { echo "no rows logged"; return 1; }
  N=$(echo "$L" | awk '{print $2}' | sort -n | tail -1); mx=$(echo "$L" | awk '{print $1}' | sort -n | tail -1); mn=$(echo "$L" | awk '{print $1}' | sort -n | head -1)
  bad=$(echo "$L" | grep -c ' false$')
  echo "$(echo "$L" | wc -l) steps, rows $mn..$mx of $N, not whole $bad"
  [ "$bad" = 0 ] || plog | grep "pane $1 row" | grep 'whole false' | head -3 | sed 's/^/    /' >&2
  [ "$bad" = 0 ] && [ "$mx" = "$N" ] && [ "$mn" -le 2 ]; }
check() { local out; out=$(pane "$2"); [ $? = 0 ] && res "$1" 1 "$3: $out" || res "$1" 0 "$3: $out"; }

$A shell am force-stop $PKG
$A shell "run-as $PKG rm -f files/live-playlist.m3u files/live-epg.xml.gz"
$A logcat -c
R=""; for n in $(seq 2 13); do R="$R,US News|c$n"; done
$A shell am start -n $HOME_ACT --es testLive "$BASE" --ez testLiveOpen true --es testLiveLast "'US News|c1'" --es testLiveRecent "'${R#,}'" >/dev/null
waitlog "live first frame" 20 >/dev/null
sleep 1.5
echo "ready in $(( $(date +%s) - T0 )) s"

# H7: OK opens the controls with Info over the bright picture
key 23; sleep 1.5; $A exec-out screencap -p > "$OUT/h7-info.png"
sc=$(elog | grep -o 'scrim [0-9]*px for controls [0-9]*px' | tail -1); echo "  $sc"
key 4; sleep 0.8
w=$(echo "$sc" | sed 's/scrim \([0-9]*\)px.*/\1/'); c=$(echo "$sc" | sed 's/.*controls \([0-9]*\)px/\1/')
[ -n "$sc" ] && [ "$w" -gt "$c" ] && res H7 1 "the fade (${w}px) reaches past the controls with Info (${c}px); screenshot h7-info.png" || res H7 0 "'$sc'"

# S1: right pane
$A logcat -c; key 22; sleep 0.6; keys 20 22; keys 19 22; key 4; sleep 0.4
check S1 right "right pane"
# S2: channel list, then Channel 1's sources, then groups
$A logcat -c; key 21; sleep 0.6; keys 20 18; keys 19 18
check S2a channels "channel list (16)"
$A logcat -c; key 22; sleep 0.6; keys 20 13; keys 19 13; key 4; sleep 0.4
check S2b sources "sources (12)"
$A logcat -c; key 21; sleep 0.6; keys 20 31; keys 19 31; key 4; sleep 0.3; key 4; sleep 0.5
check S2c groups "groups (12 + 14 playlists)"
# Down row (cards), then its TV guide button
$A logcat -c; key 20; sleep 0.6; keys 22 12; keys 21 12
check S2d down "Down row (12)"
# the Down row hides after 8 s; wait it out, reopen it, Up to its buttons, right to TV guide
sleep 9; $A logcat -c; key 20; sleep 0.6; key 19; sleep 0.4; key 22 22; sleep 0.4; key 23; sleep 1.2; keys 20 18; keys 19 18; key 4; sleep 0.4
check S2e guide "TV guide (16)"

# S3: Hold OK menu with 30 rows
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --ei testQuickRows 25 >/dev/null
waitlog "pane quick row 1 " 15 >/dev/null; keys 20 27; keys 19 27
check S3a quick "Hold OK menu (25)"
# Settings, Audio & subtitles
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testSettings 1 >/dev/null; sleep 2
key 20; sleep 0.4; key 20; sleep 0.4; key 22; sleep 0.5; keys 20 15; keys 19 15
check S3b settings "Settings, Audio & subtitles"
# the player's Subtitles panel, 15 tracks
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testMovie tt0111161 --es testMovieUrl "$BASE/film.mp4" >/dev/null
waitlog "MarqueeSubs.*video" 25 >/dev/null; sleep 1
# Up shows the controls on the timeline; Down reaches the buttons under it; then along the row to Subtitles
key 19; sleep 0.8; key 20; sleep 0.5
on() { [ "$(plog | grep -o 'button .*' | tail -1)" = "button Subtitles" ]; }
for k in $(seq 8); do on && break; key 22; sleep 0.3; done
for k in $(seq 12); do on && break; key 21; sleep 0.3; done
echo "  buttons: $(plog | grep -o 'button .*' | tr '\n' '|')"
key 23; sleep 0.8; keys 20 22; keys 19 22; sleep 0.5
check S3c player "player Subtitles panel (15 tracks)"

[ $fail = 1 ] && $A logcat -d -b crash | tail -20
echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
