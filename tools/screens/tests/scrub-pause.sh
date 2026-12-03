#!/usr/bin/env bash
# Scrub pictures made while paused, for a stream too big to fill playback's buffer. One 6 min film (320x180, a keyframe
# every 2 s, 37 spots), no Marquee server, read from the app's log (tag ScrubMaker):
#   P1 paused: "free: paused" within 2 s of the pause, the stats row "Partial | <n>/37 · <p>%" (no waiting) while
#      paused, and more than one picture made by the time play resumes
#   P2 playing again with the buffer not full: "held:" within 2 s, the row ends "· waiting for buffer" again, no new
#      picture from 1 s after the hold to 5 s after it, and playback does not stall (no "held: not ready") in that time
#   P3 a stream that fills its buffer (full speed) still makes pictures while playing: "free: buffer ..." then a
#      "Partial | <n>/37 · <p>%" row, with no pause
#   R1 then a seek to about 5:00 and a second pause: "aim: <s>" near 300 s within 2 s, the next picture made is the
#      nearest 1-minute spot not made yet, and no spot is made twice in the play ("made spot <n>", debug builds)
#   V1 while paused "reads: 1 in flight" (one read at a time, several keyframes a request); within 0.5 s of each "held:",
#      "reads: 0 in flight"
# Plays 1 and 2 read the source at 50 KB/s (the film is 39 KB/s), so the buffer never fills in the test; play 3 at full speed.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=360" -f lavfi -i "sine=frequency=440:duration=360" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 64k "$WORK/films/film.mkv" </dev/null
echo 50000 > "$WORK/rate"
SLOG="$OUT/scrub-pause-server.log"; : > "$SLOG"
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
# waits until the log holds at least <n> lines matching <pattern>: until_count <pattern> <n> <seconds>
until_count() {
  local s; s=$(date +%s%3N)
  while [ $(( $(date +%s%3N) - s )) -lt $(( $3 * 1000 )) ]; do
    if [ "$(lg | grep -Ec "$1")" -ge "$2" ]; then echo "  $2 x \"$1\" after $(( $(date +%s%3N) - s )) ms"; return 0; fi
    sleep 0.3
  done
  echo "  $2 x \"$1\" not seen in $3 s"; return 1
}
play() { # <key>
  $A shell am force-stop $P; $A logcat -c
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/film.mkv\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"$1\",\"scrubTitle\":\"tt0000003\"}'" >/dev/null
}
# the time on the TV when a key is pressed (the log's clock)
key() { $A shell "date +%s.%N; input keyevent $1" | head -1 >> "$WORK/keys"; }
echo "play 1: slow source, pause, then play again"
play fn-pause-a
until_log "ScrubMaker: waiting: buffer" 20
sleep 1
key 85   # pause
until_log "ScrubMaker: free: paused" 4
until_count "ScrubMaker: made spot" 2 15   # the film's index is read first (slowly here), then pictures
until_log "scrubbing rows: Partial \| [0-9]+/37 · [0-9]+%$" 3   # the stats row catches up (it is read every tick)
key 85   # play again
until_log "ScrubMaker: held: " 4
sleep 5.5
key "90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90 90"   # 30 x 10 s on
sleep 3
had=$(lg | grep -Ec "ScrubMaker: made spot")
key 85   # pause again
until_count "ScrubMaker: made spot" $(( had + 1 )) 10
sleep 0.5
lg > "$OUT/scrub-pause-a.txt"
cp "$WORK/keys" "$OUT/scrub-pause-keys.txt"
echo "play 2: full speed, no pause"
echo 100000000 > "$WORK/rate"
play fn-pause-b
until_log "scrubbing rows: Partial \| [0-9]+/37 · [0-9]+%$" 30
lg > "$OUT/scrub-pause-b.txt"
$A shell am force-stop $P
echo "plays took $(( $(date +%s) - T1 )) s"

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-pause-result.txt"
import re, sys
out = sys.argv[1]
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
def said(name):
    rows = []
    for l in open('%s/scrub-pause-%s.txt' % (out, name), encoding='utf-8', errors='replace'):
        m = LINE.match(l.rstrip('\n'))
        if m and m.group(3) == 'ScrubMaker': rows.append((float(m.group(1)), m.group(4)))
        if m and m.group(3) == 'AndroidRuntime': rows.append((float(m.group(1)), 'CRASH ' + m.group(4)))
    return rows
keys = [float(x) for x in open('%s/scrub-pause-keys.txt' % out).read().split()]
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
a = said('a')
for t, x in a:
    if x.startswith(('scrubbing rows:', 'free:', 'held:', 'cut ', 'aim:', 'made spot', 'reads:', 'CRASH')): print('  a %.2f %s' % (t - (keys[0] if keys else 0), x))
paused, resumed = (keys + [0, 0])[:2]
free = next((t for t, x in a if x == 'free: paused' and t >= paused), None)
rowsp = [x for t, x in a if paused <= t < resumed and re.fullmatch(r'scrubbing rows: Partial \| \d+/37 · \d+%', x)]
held = next(((t, x) for t, x in a if x.startswith('held: ') and t >= resumed), None)
atresume = next((x for t, x in a if t >= resumed and x.endswith('waiting for buffer') and x.startswith('scrubbing rows: Partial')), None)
n_resume = int(re.search(r'\| (\d+)/', atresume).group(1)) if atresume else 0
check('P1', free is not None and free - paused <= 2 and bool(rowsp) and n_resume > 1,
      '"free: paused" %s after the pause, row while paused: %s, %d pictures when play resumed' % ('%.2f s' % (free - paused) if free else 'never', rowsp[0][len('scrubbing rows: '):] if rowsp else 'none', n_resume))
if held:
    h = held[0]
    counts = [int(re.search(r'\| (\d+)/', x).group(1)) for t, x in a if h + 1 <= t <= h + 5 and x.startswith('scrubbing rows: Partial') and x.endswith('waiting for buffer')]
    before = [int(re.search(r'\| (\d+)/', x).group(1)) for t, x in a if t <= h + 1 and x.startswith('scrubbing rows: ') and re.search(r'\| (\d+)/', x)]
    base = before[-1] if before else None
    stall = [x for t, x in a if h <= t <= h + 5 and x.startswith('held: not ready')]
    ok = held[0] - resumed <= 2 and atresume is not None and all(c == base for c in counts) and not stall
    check('P2', ok, '"%s" %.2f s after play resumed, row: %s, count 1-5 s after the hold: %s, stalls: %d' % (held[1], held[0] - resumed, atresume[len('scrubbing rows: '):] if atresume else 'none', 'unchanged at %s' % base if all(c == base for c in counts) else 'changed %s' % counts, len(stall)))
else:
    check('P2', False, 'no "held:" after play resumed')
b = said('b')
fb = next((t for t, x in b if x.startswith('free: buffer')), None)
pb = next((x for t, x in b if re.fullmatch(r'scrubbing rows: Partial \| \d+/37 · \d+%', x)), None)
# R1: the aim taken at the second pause, the next picture made after it, no spot made twice
pause2 = keys[3] if len(keys) > 3 else 0
aims = [(t, int(x.split()[1])) for t, x in a if x.startswith('aim: ') and t >= pause2]
spots = [(t, int(x.split()[2])) for t, x in a if x.startswith('made spot ')]
nums = [n for t, n in spots]
if aims:
    t2, s2 = aims[0]
    before = set(n for t, n in spots if t < t2)
    want = min((sp for sp in range(0, 37, 6) if sp not in before), key=lambda sp: abs(sp - s2 // 10))
    nxt = next((n for t, n in spots if t >= t2), None)
    check('R1', t2 - pause2 <= 2 and 280 <= s2 <= 340 and nxt == want and len(nums) == len(set(nums)),
          '"aim: %d s" %.2f s after the second pause, next picture spot %s (nearest 1-minute spot not made: %d), spots made %s' % (s2, t2 - pause2, nxt, want, nums))
else:
    check('R1', False, 'no "aim:" after the second pause; spots made %s' % nums)
# V1: several reads at once while paused, none within 0.5 s of each hold
four = [t for t, x in a if x == 'reads: 1 in flight' and paused <= t < resumed]
holds = [t for t, x in a if x.startswith('held: ') and t >= paused]
late = [round(h - paused, 2) for h in holds if not any(h <= t <= h + 0.5 for t, x in a if x == 'reads: 0 in flight')]
check('V1', bool(four) and bool(holds) and not late, '"reads: 1 in flight" while paused: %s, holds %d, holds with no "reads: 0 in flight" within 0.5 s: %s' % ('yes' if four else 'no', len(holds), late or 'none'))
check('P3', fb is not None and pb is not None and not any(x == 'free: paused' for t, x in b), '%s, then row %s' % ('"free: buffer"' if fb else 'no "free: buffer"', pb[len('scrubbing rows: '):] if pb else 'never'))
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
