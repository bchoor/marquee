#!/usr/bin/env bash
# Live TV off the main thread and unloaded when left (Bikram, 2026-12-03: "when we move out of livetv, it should turn
# off and unload livetv player"; card "Combine": it keeps playing behind Live TV's own guide and channel list only).
# Stand-in only: a local server with a 4-channel playlist and a test film on 8096. Read from the debug log tag MarqueeLive.
#  S8 first Live TV open with a saved playlist: it is read and parsed on a background thread (not main)
#  L1 channel list and TV guide opened and closed: no tune, no release, no resume logged (the same player plays on)
#  L2 Home picked from the side menu: the live player is released within 1 s of leaving
#  L3 Back to Live TV: the channel is tuned again and draws its first frame
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$WORK/test.mp4"
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
BASE="http://10.0.2.2:8096"
{ echo "#EXTM3U"; for n in 1 2 3 4; do echo "#EXTINF:-1 tvg-id=\"c$n\" tvg-logo=\"$BASE/logo.png\" group-title=\"US News\",Channel $n"; echo "$BASE/test.mp4"; done; } > "$WORK/playlist.m3u"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result.txt"; }
elog() { $A logcat -d -s MarqueeLive:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
key() { $A shell input keyevent "$@"; }

$A shell am force-stop $PKG
$A shell "run-as $PKG rm -f files/live-playlist.m3u"
$A logcat -c
$A shell am start -n $HOME_ACT --es testLive "$BASE" --ez testLiveOpen true >/dev/null
echo "ready in $(( $(date +%s) - T0 )) s"
waitlog "live first frame" 12 >/dev/null
L=$(elog); echo "$L"
p=$(echo "$L" | grep -o 'playlist read and parsed ([0-9]* channels) on [A-Za-z0-9_-]*' | head -1)
echo "$p" | grep -q 'on marquee-live-load' && res S8 1 "$p" || res S8 0 "parse line: '${p:-none}' (build without the change logs none)"
if [ -z "$p" ]; then echo "total $(( $(date +%s) - T0 )) s (build without the change: L1-L3 not run)" | tee -a "$OUT/result.txt"; exit $fail; fi

# L1: channel list (Left), closed (Back); TV guide (Right, Down x3, OK), closed (Back)
$A logcat -c
key 21; sleep 1; key 4; sleep 0.6
key 22; sleep 0.6; key 20 20 20; sleep 0.4; key 23; sleep 1; key 4; sleep 1
L=$(elog); n=$(echo "$L" | grep -cE 'live tune|released|unload|resumed')
[ "$n" = 0 ] && res L1 1 "list and guide opened and closed: no tune, release or resume" || res L1 0 "$(echo "$L" | tr '\n' ';')"

# L2: Back opens the side menu on Home, OK picks it
$A logcat -c
key 4; sleep 0.6; key 23
waitlog "released" 3 >/dev/null; sleep 0.5
L=$(elog); u=$(echo "$L" | grep -o 'live unload at [0-9]*' | awk '{print $4}'); r=$(echo "$L" | grep -o 'released at [0-9]*' | awk '{print $3}')
top=$($A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1)
[ -n "$u" ] && [ -n "$r" ] && [ $(( r - u )) -le 1000 ] && [ "$top" = LiveHomeActivity ] && res L2 1 "Home opened ($top); player released $(( r - u )) ms after leaving" \
  || res L2 0 "front '$top', unload '${u:-none}', released '${r:-none}'"

# L3: Back to Live TV: tuned again, first frame
$A logcat -c
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1; }
# Back until Live TV is in front again (Home may first close its menu), then up to 10 s for the tune and its first frame
for k in 1 2 3; do key 4; sleep 1; [ "$(front)" = PlayerActivity ] && break; done
echo "Live TV in front after $k Back"
waitlog "live tune" 4 >/dev/null; waitlog "live first frame" 10 >/dev/null
L=$(elog); t=$(echo "$L" | grep -c 'live tune'); f=$(echo "$L" | grep -c 'live first frame')
[ "$t" -ge 1 ] && [ "$f" -ge 1 ] && res L3 1 "back on Live TV: tuned again ($t), first frame drawn" || res L3 0 "tunes $t, first frames $f: $(echo "$L" | tr '\n' ';')"

echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
