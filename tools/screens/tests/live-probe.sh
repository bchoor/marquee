#!/usr/bin/env bash
# Live TV source checks (Bikram, 2026-12-06: "do a quick ping of those sources ... lazily", "then we ask the user if they
# want to switch", "there's also language"; /mnt/project-files/live-smooth/criteria.md C6-C11). Stand-in only:
# tools/screens/live-cushion-standin.py's /m/ and /one/ sources (HLS with clock times, 2 s segments of about 8 Mbps,
# 720p and 1080p). Each source's line speed is in its address (/m/<height>-<lang>-<Mbps>/). One emulator at a time.
#  Run A, channel 1 = 720p English at 10 Mbps | 1080p Spanish at 10 Mbps | 1080p English at 24 Mbps; source 1 gets a
#     20 s gap 3 s in (one stall), and the Sources panel is opened at once:
#   C6 sources 2 and 3 are checked one at a time (the second starts after the first's result), the first only 20 s or more
#      after play resumed from the stall, none while stalled; each result logs res, bitrate, delivery, start ms, audio
#   C7 the Sources panel shows "checking…" for 2 and 3 first, then res · language · delivery× for every source
#   C8 "Better source found" offers source 3; OK switches to it (the stand-in serves source 3's segments after OK)
#  Run B, same channel, no gap: C8 Back keeps source 1 (no source 3 segment after Back, source 1's keep coming)
#  Run C, 720p Spanish | 720p English, both 24 Mbps: C9 the offer is source 2 (English, the app's audio language);
#     C8 the offer stays up 10 s (offer to expired, ±0.5 s)
#  Run D, 1080p English | 720p English | 1080p Spanish, all 24 Mbps: C10 "none better", no offer
#  Run E, on a host allowing one stream: 720p English 24 | 720p English 30 | 1080p English 30:
#   C11 a 429 on source 2 skips only that source: source 3 is still checked (was: no request at all for it; changed 2026-12-07,
#       Bikram: no bans), source 1's segments keep coming and no stall after the 429
#  Run F, 720p Spanish | 720p English: C12 while "Better source found" shows, the arrows (Right, Up, Left) stay on it (no panel
#     opens, the offer stays) and OK then switches (Bikram, 2026-12-07 on the Sony: "there was no way to get focus on it")
set -u
OUT=${OUT:-screens}
PORT=${PORT:-8098}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
mkdir -p "$OUT" "$WORK/h" "$WORK/h1080"
R="$OUT/result-probe.txt"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
for size in 1280x720:h 1920x1080:h1080; do
  ffmpeg -loglevel error -f lavfi -i testsrc=size=${size%%:*}:rate=25:duration=240 -f lavfi -i sine=frequency=440:duration=240 \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -keyint_min 50 -sc_threshold 0 \
    -b:v 8M -minrate 8M -maxrate 8M -bufsize 4M -x264-params nal-hrd=cbr -c:a aac -b:a 64k \
    -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename "$WORK/${size##*:}/s%d.ts" "$WORK/${size##*:}/all.m3u8" &
done
wait
echo "segments ready in $(( $(date +%s) - T0 )) s" | tee -a "$R"
BASE="http://10.0.2.2:$PORT"
SERVER=
serve() { [ -n "$SERVER" ] && kill $SERVER 2>/dev/null; rm -f "$WORK/gap"; : > "$WORK/server.log"; python3 "$HERE/live-cushion-standin.py" "$PORT" "$WORK/server.log" "$WORK" </dev/null >/dev/null 2>&1 & SERVER=$!; sleep 1; }
trap 'kill $SERVER 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$R"; }
elog() { $A logcat -d -v epoch -s MarqueeLive:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
# open SOURCES: the channel list's channels all have these sources ("a|b|c"), channel 1 plays
open() {
  serve
  local files=$1
  python3 - "$BASE" "$files" > "$WORK/playlist.m3u" <<'PY'
import sys
base, files = sys.argv[1], sys.argv[2].split("|")
print("#EXTM3U")
for n in range(1, 5):
    for f in files: print('#EXTINF:-1 tvg-id="c%d" tvg-logo="%s/logo.png" group-title="US News",Channel %d\n%s/%s' % (n, base, n, base, f))
PY
  $A shell am force-stop $PKG
  $A shell "run-as $PKG rm -f files/live-playlist.m3u"
  $A logcat -c
  $A shell am start -n $HOME_ACT --es testLive "$BASE" --es testLiveFile "'$files'" --es testLiveLast "'US News|c1'" --ez testLiveOpen true >/dev/null
  waitlog "cushion target .*started" 30
}
# the stand-in's requests for a source's segments after a time: count
segs_after() { awk -v t="$2" -v p="$1" '$1 > t && index($2, p) == 1 && $2 ~ /\.ts$/' "$WORK/server.log" | wc -l | tr -d ' '; }
keep() { elog > "$OUT/log-probe-$1.txt"; cp "$WORK/server.log" "$OUT/server-probe-$1.log"; }

# ---- Run A: C6, C7, C8 (OK)
S1=m/720-en-10; S2=m/1080-es-10; S3=m/1080-en-24
open "$S1/index.m3u8|$S2/index.m3u8|$S3/index.m3u8" || { res C6 0 "channel drew no picture: $(elog | tail -5 | tr '\n' ';')"; exit 1; }
sleep 3
echo "$(( $(date +%s) + 20 )) /$S1/" > "$WORK/gap"
$A shell input keyevent 21; sleep 1; $A shell input keyevent 22; sleep 1
$A exec-out screencap -p > "$OUT/C7-sources-checking.png"
# the panel redraws as each check ends: wait for source 3's line to have its numbers
until=$(( $(date +%s) + 90 ))
while [ "$(date +%s)" -lt "$until" ]; do elog | grep 'sources panel' | tail -1 | grep -q 'Source 3 · [0-9]' && break; sleep 0.3; done
$A exec-out screencap -p > "$OUT/C7-sources-done.png"
$A shell input keyevent 4; sleep 0.5; $A shell input keyevent 4
waitlog "probe offer source\|probe none better" 5
sleep 0.5
OKAT=$(date +%s.%N)
$A shell input keyevent 23
sleep 12
keep A
L=$(elog)
C6=$(echo "$L" | python3 -c '
import re, sys
rows = [(float(l.split()[0]), l.split("MarqueeLive: ", 1)[1].strip()) for l in sys.stdin if "MarqueeLive: " in l and re.match(r"\s*\d", l)]
resume = [t for t, m in rows if m.endswith(", playing again")]
stall = [t for t, m in rows if m.endswith(", stall")]
starts = [(t, m) for t, m in rows if re.match(r"probe source \d of \d starts", m)]
results = [(t, m) for t, m in rows if re.match(r"probe source \d of \d: res", m)]
full = [m for t, m in results if all(k in m for k in ("res ", "bitrate ", "delivery ", "start ", "audio "))]
bad = []
if not stall or not resume: bad.append("no stall/resume seen (gap did not bite)")
if len(starts) != 2 or len(results) != 2: bad.append("%d starts, %d results" % (len(starts), len(results)))
if starts and resume and starts[0][0] - resume[-1] < 20: bad.append("first check %.1f s after resume" % (starts[0][0] - resume[-1]))
during = [m for t, m in starts if any(s <= t <= (min([r for r in resume if r > s] or [9e9])) for s in stall)]
if during: bad.append("started while stalled: %s" % during)
if len(starts) == 2 and len(results) == 2 and starts[1][0] < results[0][0]: bad.append("second started before the first ended")
if len(full) != len(results): bad.append("result line missing a field")
print(("1 " if not bad else "0 ") + "; ".join(bad + [m for t, m in starts + results]) + "; resumed %.1f, stalls %d" % ((resume or [0])[-1], len(stall)))
')
res C6 "${C6%% *}" "${C6#* }"
P1=$(echo "$L" | grep 'sources panel' | head -1 | sed 's/.*sources panel/panel first:/')
P2=$(echo "$L" | grep 'sources panel' | grep 'Source 3 · [0-9]' | head -1 | sed 's/.*sources panel/panel done:/')
if echo "$P1" | grep -q 'Source 2 · checking…' && echo "$P1" | grep -q 'Source 3 · checking…' \
   && echo "$P2" | grep -qE 'Source 1 · [0-9]+p · [A-Z][a-z]+ · [0-9.]+×' && echo "$P2" | grep -qE 'Source 2 · [0-9]+p · [A-Z][a-z]+ · [0-9.]+×' \
   && echo "$P2" | grep -qE 'Source 3 · [0-9]+p · [A-Z][a-z]+ · [0-9.]+×'; then res C7 1 "$P1 / $P2"; else res C7 0 "$P1 / $P2"; fi
OFFER=$(echo "$L" | grep -o 'probe offer source.*' | head -1)
TAKEN=$(echo "$L" | grep -o 'probe offer taken.*' | head -1)
N3=$(segs_after "/$S3/" "$OKAT")
if echo "$OFFER" | grep -q 'probe offer source 3:' && [ -n "$TAKEN" ] && [ "$N3" -ge 3 ]; then res C8 1 "OK: $OFFER; $TAKEN; source 3 segments after OK: $N3"
else res C8 0 "OK: offer '$OFFER'; '$TAKEN'; source 3 segments after OK: $N3"; fi

# ---- Run B: C8 (Back)
open "$S1/index.m3u8|$S2/index.m3u8|$S3/index.m3u8" || { res C8 0 "Back run: no picture"; exit 1; }
waitlog "probe offer source\|probe none better" 60
BACKAT=$(date +%s.%N)
$A shell input keyevent 4
sleep 12
keep B
L=$(elog)
OFFER=$(echo "$L" | grep -o 'probe offer source.*' | head -1)
STAY=$(echo "$L" | grep -o 'probe offer stays.*' | head -1)
N3=$(segs_after "/$S3/" "$BACKAT"); N1=$(segs_after "/$S1/" "$BACKAT")
if echo "$OFFER" | grep -q 'probe offer source 3:' && [ -n "$STAY" ] && [ "$N3" = 0 ] && [ "$N1" -ge 3 ]; then res C8 1 "Back: $OFFER; $STAY; after Back source 3 segments $N3, source 1 segments $N1"
else res C8 0 "Back: offer '$OFFER'; '$STAY'; after Back source 3 segments $N3, source 1 segments $N1"; fi

# ---- Run C: C9 (language), and the offer's 10 s
open "m/720-es-24/index.m3u8|m/720-en-24/index.m3u8" || { res C9 0 "no picture"; exit 1; }
waitlog "probe offer source\|probe none better" 60
waitlog "probe offer expired" 15
keep C
L=$(elog)
OFFER=$(echo "$L" | grep -o 'probe offer source.*' | head -1)
if echo "$OFFER" | grep -q 'probe offer source 2: Source 2 · 720p · English'; then res C9 1 "$OFFER"; else res C9 0 "offer '$OFFER'; $(echo "$L" | grep -o 'probe none better.*')"; fi
UP=$(echo "$L" | awk '/probe offer source/ {a=$1} /probe offer expired/ {b=$1} END {if (a && b) printf "%.1f", b - a}')
if [ -n "$UP" ] && awk -v u="$UP" 'BEGIN {exit !(u >= 9.5 && u <= 10.5)}'; then res C8 1 "offer shown $UP s, then expired"; else res C8 0 "offer shown '${UP}' s"; fi

# ---- Run D: C10
open "m/1080-en-24/index.m3u8|m/720-en-24/index.m3u8|m/1080-es-24/index.m3u8" || { res C10 0 "no picture"; exit 1; }
waitlog "probe offer source\|probe none better" 60
sleep 3
keep D
L=$(elog)
if echo "$L" | grep -q 'probe none better' && ! echo "$L" | grep -q 'probe offer source'; then res C10 1 "$(echo "$L" | grep -o 'probe none better.*')"
else res C10 0 "$(echo "$L" | grep -o 'probe offer source.*\|probe none better.*' | head -2 | tr '\n' ';')"; fi

# ---- Run E: C11
open "one/720-en-24/index.m3u8|one/720-en-30/index.m3u8|one/1080-en-30/index.m3u8" || { res C11 0 "no picture"; exit 1; }
waitlog "refused, no more checks" 60
sleep 15
keep E
L=$(elog)
REF=$(grep -c ' 429 0$' "$WORK/server.log"); AT=$(awk '$3 == 429 {print $1; exit}' "$WORK/server.log")
N3=$(grep -c '/one/1080-en-30/' "$WORK/server.log"); N1=$(segs_after "/one/720-en-24/" "${AT:-0}")
ST=$(echo "$L" | awk -v t="${AT:-0}" '$1 > t && /, stall$/' | wc -l | tr -d ' ')
if [ "$REF" -ge 1 ] && [ "$N3" -ge 1 ] && [ "$N1" -ge 5 ] && [ "$ST" = 0 ]; then res C11 1 "429s $REF; source 3 requests $N3; source 1 segments after the 429: $N1; stalls after: $ST; $(echo "$L" | grep -o 'probe source [23].*refused.*' | tr '\n' ' ')"
else res C11 0 "429s $REF; source 3 requests $N3; source 1 segments after the 429: $N1; stalls after: $ST"; fi

# ---- Run F: C12
open "m/720-es-24/index.m3u8|m/720-en-24/index.m3u8" || { res C12 0 "no picture"; exit 1; }
waitlog "probe offer source" 60
$A shell input keyevent 22; sleep 0.5; $A shell input keyevent 19; sleep 0.5; $A shell input keyevent 21; sleep 0.5; $A shell input keyevent 23
waitlog "probe offer taken" 5
keep F
L=$(elog)
OFF=$(echo "$L" | grep -o 'probe offer .*' | tr '\n' ';')
if echo "$OFF" | grep -q 'probe offer taken, switching to source 2' && ! echo "$OFF" | grep -q 'a panel opened\|expired'; then res C12 1 "$OFF"; else res C12 0 "$OFF"; fi

exit $fail
