#!/usr/bin/env bash
# Live TV subtitles wherever the channel has them (Bikram, 2026-12-03: "I want to make sure that at least we are
# getting the subtitles if we can get them"). Settings stay at their default (Subtitles: Forced only).
# Stand-in only: a local server with two HLS channels, each with a WebVTT subtitle track marked DEFAULT=NO.
#  C1 channel 1, subtitle track tagged English: subtitle words on screen within 10 s of its first frame
#  C2 channel 2, subtitle track with no language tag (like the Pluto copies): the same
# Read from the debug log (MarqueeLive first frame, MarqueeSubs first cue) plus a screenshot each.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
printf 'WEBVTT\n\n00:00:00.000 --> 00:02:00.000\nLIVE SUBTITLE TEST\n' > "$WORK/s.vtt"
mkdir -p "$WORK/h"
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=60 -i "$WORK/s.vtt" -map 0:v -map 1:s \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 20 -c:s webvtt -f hls -hls_time 2 -hls_list_size 0 \
  -master_pl_name unused.m3u8 -var_stream_map "v:0,s:0,sgroup:subs" "$WORK/h/v%v.m3u8"
for n in 1 2 3 4; do
  LANG_ATTR=""; [ "$n" = 1 ] && LANG_ATTR='LANGUAGE="en",'
  printf '#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",%sNAME="English",DEFAULT=NO,AUTOSELECT=YES,FORCED=NO,URI="h/v0_vtt.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=320x180,CODECS="avc1.42c00d",SUBTITLES="subs"\nh/v0.m3u8\n' "$LANG_ATTR" > "$WORK/c$n.m3u8"
done
BASE="http://10.0.2.2:8096"
{ echo "#EXTM3U"; for n in 1 2 3 4; do echo "#EXTINF:-1 tvg-id=\"c$n\" tvg-logo=\"$BASE/logo.png\" group-title=\"US News\",Channel $n"; echo "$BASE/c$n.m3u8"; done; } > "$WORK/playlist.m3u"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "ready in $(( $(date +%s) - T0 )) s"
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result.txt"; }
elog() { $A logcat -d -s MarqueeLive:I MarqueeSubs:I | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }

one() { # $1 criterion, $2 channel number, $3 what its track is
  $A shell am force-stop $PKG
  $A shell "run-as $PKG rm -f files/live-playlist.m3u"
  $A logcat -c
  $A shell am start -n $HOME_ACT --es testLive "$BASE" --es testLiveFile "c{n}.m3u8" --es testLiveLast "'US News|c$2'" --ez testLiveOpen true >/dev/null
  if ! waitlog "live first frame" 12; then res "$1" 0 "channel $2 drew no first frame: $(elog | tr '\n' ';')"; return; fi
  waitlog "first subtitle cue shown" 10
  $A exec-out screencap -p > "$OUT/$1-channel$2.png"
  local L; L=$(elog); echo "$L"
  echo "$L" | grep -q "first subtitle cue shown" && res "$1" 1 "channel $2 ($3): $(echo "$L" | grep -o 'first subtitle cue shown.*' | head -1)" \
    || res "$1" 0 "channel $2 ($3): no subtitle cue within 10 s of the first frame"
}
one C1 1 "track tagged English"
one C2 2 "track with no language tag"
$A shell am force-stop $PKG
echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
