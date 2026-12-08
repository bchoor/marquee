#!/usr/bin/env bash
# An MKV whose Cues are named only by a second SeekHead at the end of the file (the streammount F1 file that showed
# "None in file", 2026-12-08). One 6 min film made here, rewritten by mkv-chain.py; played as an searchsrc link (so the
# index is read on its own, EasyIndex) from the stand-in source, no Marquee server. Read from the app's log:
#   C1 chained file: the index comes in through the second SeekHead ("named by the second SeekHead", then "index in
#      after"), never "the file has no index" (the stats row End index reads Ready exactly when the index is in)
#   C2 chained file: scrub pictures are made ("ScrubMaker: pictures [1-9]"), no "cannot: an MKV with no Cues"
#   C3 the same film unchanged (Cues named directly): "index in after" and scrub pictures, no second-SeekHead read
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=360" -f lavfi -i "sine=frequency=440:duration=360" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 64k "$WORK/films/film.mkv" </dev/null
cp "$WORK/films/film.mkv" "$WORK/films/chain.mkv"
python3 "$HERE/mkv-chain.py" "$WORK/films/chain.mkv"
PORT=${SOURCE_PORT:-8196}
SLOG="$OUT/mkv-chain-server.log"; : > "$SLOG"
SOURCE_PORT=$PORT MARQUEE_PORT=$((PORT + 1)) python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
$A shell setprop log.tag.ScrubMaker DEBUG
$A shell setprop log.tag.MarqueeEasy DEBUG
$A shell pm clear $P >/dev/null
lg() { $A logcat -d -v epoch -s ScrubMaker:D MarqueeEasy:D AndroidRuntime:E | grep -E "ScrubMaker|MarqueeEasy|AndroidRuntime"; }
# milliseconds (macOS date has no %3N)
ms() { python3 -c 'import time; print(int(time.time() * 1000))'; }
until_log() {
  local s; s=$(ms) || return 1
  while [ $(( $(ms) - s )) -lt $(( $2 * 1000 )) ]; do
    if lg | grep -Eq "$1"; then echo "  \"$1\" after $(( $(ms) - s )) ms"; return 0; fi
    sleep 0.5
  done
  echo "  \"$1\" not seen in $2 s"; return 1
}
play() { # <file> <scrub key>
  $A shell am force-stop $P; $A logcat -c
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:$PORT/$1\",\"title\":\"Chain test\",\"plain\":true,\"provider\":\"searchsrc\",\"accent\":\"#FF8A3D\",\"scrubKey\":\"$2\",\"scrubTitle\":\"tt0000005\"}'" >/dev/null
}
R=0
echo "play 1: chained index"
play chain.mkv chain-$(date +%s)
until_log "named by the second SeekHead" 30 && until_log "MarqueeEasy: index in after" 30 && echo "C1 PASS" || { echo "C1 FAIL"; R=1; }
if lg | grep -q "the file has no index"; then echo "C1 FAIL: no index said"; R=1; fi
until_log "ScrubMaker: pictures [1-9]" 60 && echo "C2 PASS" || { echo "C2 FAIL"; R=1; }
if lg | grep -q "an MKV with no Cues"; then echo "C2 FAIL: no Cues said"; R=1; fi
lg | grep -E "MarqueeEasy: (index|the file|second)|ScrubMaker: (cannot|index|pictures)" | head -12 > "$OUT/mkv-chain-1.txt"
echo "play 2: Cues named directly"
play film.mkv direct-$(date +%s)
until_log "MarqueeEasy: index in after" 30 && until_log "ScrubMaker: pictures [1-9]" 60 && ! lg | grep -q "second SeekHead" && echo "C3 PASS" || { echo "C3 FAIL"; R=1; }
lg | grep -E "MarqueeEasy: (index|the file|second)|ScrubMaker: (cannot|index|pictures)" | head -12 > "$OUT/mkv-chain-2.txt"
cat "$OUT/mkv-chain-1.txt" "$OUT/mkv-chain-2.txt"
$A shell am force-stop $P
# every check printed its verdict, or the run is a fail
[ "$(grep -c . "$OUT/mkv-chain-1.txt")" -gt 0 ] || R=1
exit $R
