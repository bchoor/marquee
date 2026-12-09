#!/usr/bin/env bash
# Live TV subtitles (Bikram, 2026-12-03): off by default (live captions often run late); turned on for a given channel
# from the player Subtitles menu, and the TV remembers that channel (SQLite).
# Stand-in only: a local server with HLS channels, each with an English WebVTT subtitle track
# (channel 1 tagged English and marked DEFAULT=YES; channel 2 with no language tag, like the Pluto copies).
#  C1 channel 1 opens with no subtitles (none within 6 s of its first frame), though its track is marked default
#  C2 Down, Down (player menu), Subtitles, its track: subtitles show, and the choice is written for channel 1
#  C3 the app closed and opened again on channel 1: its subtitles show by themselves; then Off picked, reopened: still off
#  C4 channel 2 still opens without (per channel); turned on there and reopened, its untagged track shows
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
# a short line every 2 s, as live captions come (a track switched on mid-line shows from its next line)
{ printf 'WEBVTT\n\n'; for i in $(seq 0 2 118); do printf '00:%02d:%02d.000 --> 00:%02d:%02d.900\nLIVE SUBTITLE %d\n\n' $((i/60)) $((i%60)) $(((i+1)/60)) $(((i+1)%60)) $i; done; } > "$WORK/s.vtt"
mkdir -p "$WORK/h"
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=120 -i "$WORK/s.vtt" -map 0:v -map 1:s \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 20 -c:s webvtt -f hls -hls_time 2 -hls_list_size 0 \
  -master_pl_name unused.m3u8 -var_stream_map "v:0,s:0,sgroup:subs" "$WORK/h/v%v.m3u8"
for n in 1 2 3 4; do
  ATTR='DEFAULT=NO,'; [ "$n" = 1 ] && ATTR='LANGUAGE="en",DEFAULT=YES,'
  printf '#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",%sNAME="English",AUTOSELECT=YES,FORCED=NO,URI="h/v0_vtt.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=320x180,CODECS="avc1.42c00d",SUBTITLES="subs"\nh/v0.m3u8\n' "$ATTR" > "$WORK/c$n.m3u8"
done
BASE="http://10.0.2.2:8096"
{ echo "#EXTM3U"; for n in 1 2 3 4; do echo "#EXTINF:-1 tvg-id=\"c$n\" tvg-logo=\"$BASE/logo.png\" group-title=\"US News\",Channel $n"; echo "$BASE/c$n.m3u8"; done; } > "$WORK/playlist.m3u"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "ready in $(( $(date +%s) - T0 )) s"
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result.txt"; }
elog() { $A logcat -d -s MarqueeLive:D MarqueeSubs:D MarqueeStore:D MarqueeFocus:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
key() { $A shell input keyevent "$@"; }
cue() { elog | grep -q "first subtitle cue shown"; }

open() { # channel number: the app closed, then Live TV opened on that channel, until its first frame
  $A shell am force-stop $PKG
  $A shell "run-as $PKG rm -f files/live-playlist.m3u"
  $A logcat -c
  $A shell am start -n $HOME_ACT --es testLive "$BASE" --es testLiveFile "c{n}.m3u8" --es testLiveLast "'US News|c$1'" --ez testLiveOpen true >/dev/null
  waitlog "live first frame" 12
}
turnOn() { # player menu, Subtitles, the channel's track; waits for the choice to be written
  key 20; sleep 0.8; key 20; sleep 1
  local i=0
  until elog | grep -q "focus ctl_subtitles"; do i=$((i+1)); [ $i -gt 12 ] && return 1; key 22; sleep 0.4; done
  key 23; sleep 0.8; key 20; sleep 0.4; key 23
  waitlog "write live subs" 3
}
turnOff() { # player menu, Subtitles (the shown track has focus), Up to Off
  key 20; sleep 0.8; key 20; sleep 1
  local i=0
  until elog | grep -q "focus ctl_subtitles"; do i=$((i+1)); [ $i -gt 12 ] && return 1; key 22; sleep 0.4; done
  key 23; sleep 0.8; key 19; sleep 0.4; key 23
  waitlog "write live subs US News|c1 false" 3
}

# C1
open 1 || { res C1 0 "channel 1 drew no first frame"; exit 1; }
sleep 6
L=$(elog)
if ! cue && echo "$L" | grep -q "live subtitles off for US News|c1"; then res C1 1 "channel 1 opened, subtitles off, no subtitle in 6 s"; else res C1 0 "$(echo "$L" | grep -E 'subtitle' | tr '\n' ';')"; fi
$A exec-out screencap -p > "$OUT/C1-default-off.png"

# C2
$A logcat -c
if turnOn && waitlog "first subtitle cue shown" 10; then
  res C2 1 "$(elog | grep -o 'live subtitles remembered on for [^ ]* *[^ ]*' | head -1); $(elog | grep -o 'first subtitle cue shown.*' | head -1)"
else res C2 0 "$(elog | grep -E 'focus|live subtitles|write live|cue' | tail -8 | tr '\n' ';')"; fi
$A exec-out screencap -p > "$OUT/C2-turned-on.png"

# C3
open 1 && waitlog "first subtitle cue shown" 10
L=$(elog)
if echo "$L" | grep -q "live subtitles on for US News|c1" && cue; then
  $A exec-out screencap -p > "$OUT/C3-remembered.png"
  $A logcat -c
  turnOff
  open 1; sleep 6
  L=$(elog)
  if ! cue && echo "$L" | grep -q "live subtitles off for US News|c1"; then res C3 1 "reopened on channel 1: subtitles on and shown; Off picked, reopened: off, none in 6 s"
  else res C3 0 "after Off: $(echo "$L" | grep -E 'subtitle' | tr '\n' ';')"; fi
else res C3 0 "$(echo "$L" | grep -E 'subtitle' | tr '\n' ';')"; fi

# C4
open 2; sleep 6
L=$(elog)
if ! cue && echo "$L" | grep -q "live subtitles off for US News|c2"; then
  $A logcat -c
  turnOn
  open 2 && waitlog "first subtitle cue shown" 10
  L=$(elog)
  if echo "$L" | grep -q "live subtitles on for US News|c2" && cue; then res C4 1 "channel 2 opened off; turned on and reopened, its untagged track shows"
  else res C4 0 "after turning on: $(echo "$L" | tail -12 | tr '\n' ';')"; fi
else res C4 0 "channel 2 did not open off: $(echo "$L" | grep -E 'subtitle' | tr '\n' ';')"; fi
$A exec-out screencap -p > "$OUT/C4-channel2.png"
$A shell am force-stop $PKG
echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
