#!/usr/bin/env bash
# Live TV's cushion and live stats for any live stream, wherever it opens from (Bikram, 2026-12-06: "a generalized way
# where this experience is made for anything that's a live video stream"; /mnt/project-files/live-smooth/general-plan.md
# G1-G4). Stand-in only: tools/screens/live-cushion-standin.py, opened through Play as a film would be (testMovie), so
# the stream carries no live flag. One emulator at a time.
#  G1 /c1.m3u8 (live HLS, no end): "live stream found" logged, the cushion starts; a 10 s gap makes one stall and the aim grows
#  G2 same stream: Stats > Connection is the live column (Cushion, Longest gap, Delivery rows)
#  G3 /vod.m3u8 (a rerun: HLS with an end): no "live stream found", no cushion line; the stats show the film
#     Connection column (Buffered row, no Cushion row); 9 Right presses on the timeline (5 s steps) move the
#     player there (it moves 30 s or more forward, and 3 s later the position is between the aim and aim + 6 s)
#  G4 /film.mp4: no "live stream found", no cushion line, and a first frame
set -u
OUT=${OUT:-screens}
PORT=${PORT:-8099}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
mkdir -p "$OUT" "$WORK/h"
R="$OUT/result-any.txt"
ffmpeg -loglevel error -f lavfi -i testsrc=size=1280x720:rate=25:duration=300 -f lavfi -i sine=frequency=440:duration=300 \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -keyint_min 50 -sc_threshold 0 -b:v 4M -c:a aac -b:a 64k \
  -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename "$WORK/h/s%d.ts" "$WORK/h/all.m3u8"
ffmpeg -loglevel error -f lavfi -i testsrc=size=1280x720:rate=25:duration=60 -f lavfi -i sine=frequency=440:duration=60 \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -movflags +faststart "$WORK/film.mp4"
BASE="http://10.0.2.2:$PORT"
python3 "$HERE/live-cushion-standin.py" "$PORT" "$WORK/server.log" "$WORK" </dev/null >/dev/null 2>&1 & SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
sleep 1
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$R"; }
elog() { $A logcat -d -s MarqueeLive:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
play() {
  $A shell am force-stop $PKG
  $A logcat -c
  : > "$WORK/server.log"
  $A shell am start -n $HOME_ACT --es testMovie tt9100001 --es testMovieUrl "$BASE/$1" >/dev/null
}

# Stats: the player menu, Right to the stats button, OK
openstats() {
  $A shell input keyevent 20; sleep 0.8; $A shell input keyevent 20; sleep 1
  for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
    [ "$($A shell dumpsys activity top | grep -E 'app:id/ctl_' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'ctl_[a-z]+' | head -1)" = ctl_stats ] && break
    $A shell input keyevent 22; sleep 0.4
  done
  $A shell input keyevent 23; sleep 3
  $A exec-out screencap -p > "$1"
}

# ---- G1, G2: a live stream opened as a film
play c1.m3u8
waitlog "cushion target .*started" 40
sleep 10
B=$(elog | grep -o 'cushion target [0-9]*' | tail -1 | grep -o '[0-9]*$')
echo $(( $(date +%s) + 10 )) > "$WORK/gap"; sleep 25
L=$(elog); echo "$L" > "$OUT/log-any-live.txt"
FOUND=$(echo "$L" | grep -o 'live stream found.*' | head -1)
S=$(echo "$L" | grep -c ', stall$')
T=$(echo "$L" | grep -o 'cushion target [0-9]*' | tail -1 | grep -o '[0-9]*$')
if [ -n "$FOUND" ] && [ "$S" = 1 ] && [ -n "$B" ] && [ "${T:-0}" -gt "$B" ]; then res G1 1 "$FOUND; aim $B -> $T ms; stalls $S"
else res G1 0 "found '$FOUND'; aim '$B' -> '$T' ms; stalls $S"; fi
openstats "$OUT/G2-stats.png"
P=$(elog | grep 'stats connection' | tail -1 | sed 's/.*stats connection/stats connection/')
if echo "$P" | grep -q 'Cushion: [^n]' && echo "$P" | grep -q 'Longest gap: [^n]' && echo "$P" | grep -q 'Delivery: [^n]'; then res G2 1 "$P"; else res G2 0 "panel '$P'"; fi

# ---- G3: a rerun (an HLS with an end)
play vod.m3u8
sleep 15
$A logcat -c
for i in 1 2 3 4 5 6 7 8 9; do $A shell input keyevent 22; sleep 0.3; done
sleep 8
L=$(elog); S=$($A logcat -d -s MarqueeSeek:D | grep -v '^-'); echo "$L" > "$OUT/log-any-vod.txt"; echo "$S" >> "$OUT/log-any-vod.txt"; cp "$WORK/server.log" "$OUT/server-any-vod.log"
FROM=$(echo "$S" | grep -o 'skip from [0-9]*' | tail -1 | grep -o '[0-9]*$')
AIM=$(echo "$S" | grep -o 'to [0-9]* ms' | tail -1 | grep -o '[0-9]*')
POS=$(echo "$S" | grep -o 'position [0-9]* ms' | tail -1 | grep -o '[0-9]*')
LIVE=$(echo "$L" | grep -c 'live stream found\|cushion target')
openstats "$OUT/G3-stats.png"
P=$(elog | grep 'stats .*connection' | tail -1 | sed 's/.*stats /stats /'); echo "$P" >> "$OUT/log-any-vod.txt"
FILM=0; echo "$P" | grep -q '^stats film connection .*Buffered: [0-9]' && ! echo "$P" | grep -q 'Cushion:' && FILM=1
# G3 passes only if all three hold: (a) no cushion/live log, (b) the film Connection column, (c) seeking works
if [ "$LIVE" = 0 ] && [ "$FILM" = 1 ] && [ -n "$FROM" ] && [ -n "$AIM" ] && [ -n "$POS" ] && [ $(( AIM - FROM )) -ge 30000 ] && [ "$POS" -ge "$AIM" ] && [ "$POS" -le $(( AIM + 6000 )) ]; then res G3 1 "no live lines; panel '$P'; skip from $FROM to $AIM ms, player at $POS ms 3 s later; $(echo "$S" | grep -c skip) skips"
else res G3 0 "live lines $LIVE; panel '$P'; skip from '$FROM' to '$AIM' ms, player at '$POS' ms 3 s later; $(echo "$S" | grep -c skip) skips"; fi

# ---- G4: a film
play film.mp4
sleep 12
L=$(elog); echo "$L" > "$OUT/log-any-film.txt"
FF=$($A logcat -d | grep -c 'first frame at')
if ! echo "$L" | grep -q 'live stream found\|cushion target' && [ "$FF" -ge 1 ]; then res G4 1 "no live lines; first frame logged"
else res G4 0 "live lines: $(echo "$L" | grep -c 'live stream found\|cushion target'); first frame lines $FF"; fi

exit $fail
