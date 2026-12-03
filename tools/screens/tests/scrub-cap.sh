#!/usr/bin/env bash
# The scrub picture maker is gentle with the film's host: one connection, several pictures a request, at most 3
# requests a second, and nothing more once the host refuses it. One 40 min film (640x360, a keyframe every 2 s, 241
# spots), no Marquee server; the source notes every connection and request (tools/screens/tests/scrub-maker.py).
#   B1 paused making for 20 s: at most 3 maker requests in any 1 s, and at most 1 maker connection open at any moment
#   B2 several pictures per request: pictures made / maker requests, measured (2 or more passes)
#   B3 the source refuses maker requests after the 10th (429): "stopped reading: <host> refused" logged once, no
#      maker request reaches the source after the refusal, and the stats row says nothing about it (log only)
#   B4 the source held to 1.5x the film's bitrate (shared by all connections), playing with a full buffer for 30 s
#      while the maker reads: no stall ("held: not ready"); each "held: buffer low, <ms>" comes within 0.5 s of the
#      buffer crossing the app's hold line (half of Load ahead, 15 s here) and is followed by "reads: 0 in flight"
#      within 0.5 s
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
ffmpeg -loglevel error -stream_loop 39 -i "$WORK/seg.mkv" -c copy "$WORK/films/a.mkv" </dev/null
ln "$WORK/films/a.mkv" "$WORK/films/refuse.mkv"
ln "$WORK/films/a.mkv" "$WORK/films/c.mkv"
BPS=$(ffprobe -v error -show_entries format=bit_rate -of csv=p=0 "$WORK/films/a.mkv")
SLOW=$(( BPS / 8 * 3 / 2 ))
echo 100000000 > "$WORK/rate"
SLOG="$OUT/scrub-cap-server.log"; : > "$SLOG"
SOURCE_SHARED=1 REFUSE_NAME=refuse.mkv REFUSE_AFTER=10 SOURCE_RATE_FILE="$WORK/rate" \
  python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "film ready in $(( $(date +%s) - T0 )) s, $(( BPS / 8 )) bytes/s, B4 source $SLOW bytes/s"
T1=$(date +%s)
$A shell setprop log.tag.ScrubMaker DEBUG
$A shell pm clear $P >/dev/null
# Load ahead 15 s (the first choice), so a full buffer is reached and lost within the test
PREF=$(printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><int name=\"buf_sec\" value=\"0\" /></map>" | base64 | tr -d '\n')
$A shell "run-as $P sh -c 'mkdir -p shared_prefs && echo $PREF | base64 -d > shared_prefs/marquee.xml'"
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
    --es stream "'{\"url\":\"http://10.0.2.2:8096/$1\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"$2\",\"scrubTitle\":\"tt0000004\"}'" >/dev/null
}
echo "play 1: paused 20 s (B1, B2)"
play a.mkv fn-cap-a
until_log "ScrubMaker: waiting: buffer" 20
$A shell input keyevent 85
until_log "ScrubMaker: free: paused" 4
sleep 20
lg > "$OUT/scrub-cap-a.txt"
echo "play 2: refused after the 10th maker request (B3)"
play refuse.mkv fn-cap-b
until_log "ScrubMaker: waiting: buffer" 20
$A shell input keyevent 85
until_log "ScrubMaker: stopped reading" 15
sleep 3
lg > "$OUT/scrub-cap-b.txt"
echo "play 3: full buffer, then the source at 1.5x the bitrate for 30 s (B4)"
play c.mkv fn-cap-c
until_log "ScrubMaker: free: buffer" 25
echo $SLOW > "$WORK/rate"
date +%s.%N > "$WORK/slow"
sleep 30
lg > "$OUT/scrub-cap-c.txt"
$A shell am force-stop $P
echo "plays took $(( $(date +%s) - T1 )) s"

python3 - "$OUT" "$(cat "$WORK/slow")" <<'PY' | tee "$OUT/scrub-cap-result.txt"
import json, re, sys
out, slow = sys.argv[1], float(sys.argv[2])
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
def said(name):
    rows = []
    for l in open('%s/scrub-cap-%s.txt' % (out, name), encoding='utf-8', errors='replace'):
        m = LINE.match(l.rstrip('\n'))
        if m and m.group(3) == 'ScrubMaker': rows.append((float(m.group(1)), m.group(4)))
        if m and m.group(3) == 'AndroidRuntime': rows.append((float(m.group(1)), 'CRASH ' + m.group(4)))
    return rows
ev = [json.loads(l) for l in open('%s/scrub-cap-server.log' % out) if l.strip()]
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
def maker(f):
    return [e for e in ev if e['what'] == 'get' and e['file'] == f and e['bounded']]
def most_in_1s(ts):
    ts = sorted(ts)
    return max((sum(1 for u in ts if t <= u < t + 1) for t in ts), default=0)
# B1
g = maker('a.mkv')
conns = set(e['conn'] for e in g)
spans = []
for c in conns:
    o = next((e['t'] for e in ev if e['what'] == 'open' and e['conn'] == c), None)
    x = next((e['t'] for e in ev if e['what'] == 'close' and e['conn'] == c), float('inf'))
    spans.append((o, x))
most_open = max((sum(1 for a, b in spans if a <= t < b) for t, _ in spans), default=0)
dur = (g[-1]['t'] - g[0]['t']) if g else 0
check('B1', bool(g) and most_in_1s([e['t'] for e in g]) <= 3 and most_open <= 1,
      '%d maker requests over %.1f s, most in any 1 s: %d; maker connections %d, most open at once: %d'
      % (len(g), dur, most_in_1s([e['t'] for e in g]), len(conns), most_open))
# B2
a = said('a')
pics = sum(1 for t, x in a if x.startswith('made spot '))
multi = [e['ranges'] for e in g if e['ranges'] > 1]
ratio = pics / len(g) if g else 0
check('B2', ratio >= 2, '%d pictures from %d maker requests (all of them, the index reads too): %.2f pictures a request; %d requests asked for several ranges, %.1f ranges each on average'
      % (pics, len(g), ratio, len(multi), sum(multi) / len(multi) if multi else 0))
# B3
b = said('b')
stops = [(t, x) for t, x in b if x.startswith('stopped reading: ')]
refused = [e for e in ev if e['what'] == 'refused' and e['file'] == 'refuse.mkv']
after = [e for e in ev if refused and e['what'] in ('get', 'refused') and e.get('file') == 'refuse.mkv' and e.get('bounded', True) and e['t'] > refused[0]['t']]
rows = [x for t, x in b if x.startswith('scrubbing rows:') and re.search('refus|stop', x, re.I)]
check('B3', len(stops) == 1 and stops[0][1] == 'stopped reading: 10.0.2.2 refused' and len(refused) == 1 and not after and not rows,
      'log: %s; refusals sent %d; maker requests after the refusal: %d; stats rows naming it: %d'
      % ([x for t, x in stops] or 'none', len(refused), len(after), len(rows)))
# B4
c = said('c')
free = next((t for t, x in c if x.startswith('free: buffer')), None)
win = [(t, x) for t, x in c if free is not None and t >= free]
stalls = [x for t, x in win if x.startswith('held: not ready')]
holds = [(t, x) for t, x in win if x.startswith('held: ')]
lows = [(t, int(re.search(r'(\d+) ms', x).group(1))) for t, x in holds if x.startswith('held: buffer low')]
late = [round(h - free, 2) for h, x in holds if not any(h <= t <= h + 0.5 for t, y in c if y == 'reads: 0 in flight')]
slowcross = [ms for t, ms in lows if ms < 7500 - 500]
gc = [e for e in maker('c.mkv') if slow <= e['t'] <= slow + 30]
for t, x in win:
    if x.startswith(('held:', 'free:', 'reads:', 'CRASH')): print('  c %.2f %s' % (t - free, x))
check('B4', free is not None and bool(gc) and not stalls and not late and not slowcross,
      'maker requests in the 30 s: %d; stalls: %d; holds: %s; holds with no "reads: 0 in flight" within 0.5 s: %s; buffer-low holds later than 0.5 s past the line: %s'
      % (len(gc), len(stalls), [x for t, x in holds] or 'none', late or 'none', slowcross or 'none'))
if any(x.startswith('CRASH') for t, x in a + b + c): check('crash', False, 'the app crashed')
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
