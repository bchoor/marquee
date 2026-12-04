#!/usr/bin/env bash
# Several scrub pictures per request on one connection, for an MP4 film too. One 40 min MP4 (640x360, a keyframe every
# 2 s, 241 spots, its index at the end as most web files have it), no Marquee server; the source notes every connection
# and request (tools/screens/tests/scrub-maker.py).
#   M7 paused making for 20 s: 2 or more pictures per maker request on average (all of them, the index reads too)
#   M2 same 20 s: at most 3 maker requests in any 1 s, at most 1 maker connection open at a time
# Maker requests are the bounded ones (bytes=a-b...); playback asks open-ended (bytes=a-).
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=640x360:rate=10:duration=60" -f lavfi -i "sine=frequency=440:duration=60" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 64k "$WORK/seg.mkv" </dev/null
ffmpeg -loglevel error -stream_loop 39 -i "$WORK/seg.mkv" -c copy "$WORK/films/a.mp4" </dev/null
echo 100000000 > "$WORK/rate"
SLOG="$OUT/scrub-mp4-server.log"; : > "$SLOG"
SOURCE_RATE_FILE="$WORK/rate" python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "film ready in $(( $(date +%s) - T0 )) s"
T1=$(date +%s)
$A shell setprop log.tag.ScrubMaker DEBUG
$A shell pm clear $P >/dev/null
lg() { $A logcat -d -v epoch -s ScrubMaker:D AndroidRuntime:E | grep -E "ScrubMaker|AndroidRuntime"; }
until_log() {
  local s; s=$(date +%s%3N)
  while [ $(( $(date +%s%3N) - s )) -lt $(( $2 * 1000 )) ]; do
    if lg | grep -Eq "$1"; then echo "  \"$1\" after $(( $(date +%s%3N) - s )) ms"; return 0; fi
    sleep 0.3
  done
  echo "  \"$1\" not seen in $2 s"; return 1
}
play() { # <file> <key>
  $A shell am force-stop $P; $A logcat -c
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/$1\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"$2\",\"scrubTitle\":\"tt0000006\"}'" >/dev/null
}
echo "play 1: paused 20 s (M7, M2)"
play a.mp4 fn-mp4-a
until_log "ScrubMaker: waiting: buffer" 20
$A shell input keyevent 85
until_log "ScrubMaker: free: paused" 4
sleep 20
lg > "$OUT/scrub-mp4-a.txt"
$A shell am force-stop $P
echo "plays took $(( $(date +%s) - T1 )) s"

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-mp4-result.txt"
import json, re, sys
out = sys.argv[1]
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
a = []
for l in open('%s/scrub-mp4-a.txt' % out, encoding='utf-8', errors='replace'):
    m = LINE.match(l.rstrip('\n'))
    if m and m.group(3) == 'ScrubMaker': a.append((float(m.group(1)), m.group(4)))
    if m and m.group(3) == 'AndroidRuntime': a.append((float(m.group(1)), 'CRASH ' + m.group(4)))
ev = [json.loads(l) for l in open('%s/scrub-mp4-server.log' % out) if l.strip()]
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
for t, x in a:
    if x.startswith(('generic:', 'several', 'reads:', 'failed', 'cannot', 'index:', 'CRASH')): print('  a ' + x)
g = [e for e in ev if e['what'] == 'get' and e['file'] == 'a.mp4' and e['bounded']]
pics = sum(1 for t, x in a if x.startswith('made spot '))
multi = [e for e in g if e['ranges'] > 1]
avg = pics / len(g) if g else 0
check('M7', avg >= 2, '%d pictures from %d maker requests: %.2f a request; %d requests carry 2+ ranges, %.1f ranges each'
      % (pics, len(g), avg, len(multi), sum(e['ranges'] for e in multi) / len(multi) if multi else 0))
ts = sorted(e['t'] for e in g)
most = max((sum(1 for u in ts if t <= u < t + 1) for t in ts), default=0)
conns = set(e['conn'] for e in g)
spans = []
for c in conns:
    o = next((e['t'] for e in ev if e['what'] == 'open' and e['conn'] == c), None)
    x = next((e['t'] for e in ev if e['what'] == 'close' and e['conn'] == c), float('inf'))
    spans.append((o, x))
most_open = max((sum(1 for p, q in spans if p <= t < q) for t, _ in spans), default=0)
check('M2', bool(g) and most <= 3 and most_open <= 1, 'most maker requests in any 1 s: %d; maker connections %d, most open at once: %d' % (most, len(conns), most_open))
if any(x.startswith('CRASH') for t, x in a): check('crash', False, 'the app crashed')
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
