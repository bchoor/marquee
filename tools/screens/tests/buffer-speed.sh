#!/usr/bin/env bash
# How fast a film from a link fills the player's buffer, and what the app's threads spend doing it (run on this build
# and, by the Test workflow, on main's). One play of a high-bitrate film (about 10 MB a second, like a 4K remux) from a
# stand-in source capped at 24 MB/s, measured for 30 s:
#   P2  bytes the player took in 30 s, and when it stopped taking them (buffer full); and CPU per app thread
#       (/proc/<pid>/task/*/stat) over the same 30 s. The two builds are compared by reading both runs' numbers.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=dev.icaruslab.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=1280x720:rate=24:duration=90,noise=alls=60:allf=t" -f lavfi -i "sine=frequency=440:duration=90" \
  -c:v libx264 -preset ultrafast -g 48 -keyint_min 48 -qp 16 -pix_fmt yuv420p -c:a aac -b:a 128k -movflags +faststart "$WORK/films/big.mp4" </dev/null
SIZE=$(stat -c %s "$WORK/films/big.mp4")
echo "film: $SIZE bytes for 90 s = $(( SIZE / 90 / 1048576 )) MB/s, made in $(( $(date +%s) - T0 )) s"
SLOG="$OUT/buffer-speed-server.log"; : > "$SLOG"
SOURCE_BYTES_PER_S=$(( 24 << 20 )) python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
$A shell pm clear $P >/dev/null
$A shell am start -n $P/dev.icaruslab.marquee.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
sleep 3
$A shell am force-stop $P; $A logcat -c
cpu() { # utime+stime ticks per thread name, of the app's process
  local pid; pid=$($A shell pidof $P | tr -d '\r')
  [ -n "$pid" ] && $A shell "for f in /proc/$pid/task/*/stat; do cat \$f; echo; done" 2>/dev/null
}
S=$(date +%s.%N)
echo "$S" > "$OUT/buffer-speed-start.txt"
$A shell am start -n $P/dev.icaruslab.marquee.PlayerActivity \
  --es stream "'{\"url\":\"http://10.0.2.2:8096/big.mp4\",\"title\":\"Buffer test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"fn-buffer\",\"scrubTitle\":\"Buffer test\"}'" >/dev/null
sleep 2
cpu > "$OUT/buffer-speed-cpu0.txt"
$A shell dumpsys gfxinfo $P reset >/dev/null
sleep 30
cpu > "$OUT/buffer-speed-cpu1.txt"
$A shell dumpsys gfxinfo $P > "$OUT/buffer-speed-gfx.txt"
$A logcat -d -s ScrubMaker:I AndroidRuntime:E > "$OUT/buffer-speed-log.txt"
$A shell am force-stop $P
python3 - "$OUT" <<'PY' | tee "$OUT/buffer-speed-result.txt"
import json, re, sys, collections
out = sys.argv[1]
start = float(open(out + '/buffer-speed-start.txt').read())
ev = [json.loads(l) for l in open(out + '/buffer-speed-server.log') if l.strip()]
sent = collections.defaultdict(int)
at = []
for e in ev:
    if e.get('what') == 'sent' and e.get('file') == 'big.mp4':
        sent[e['conn']] = e['sent']
        at.append((e['t'] - start, sum(sent.values())))
in30 = max((b for t, b in at if t <= 32), default=0)
# buffer full: the player stopped taking bytes for 3 s or more
stop = next((at[i][0] for i in range(1, len(at)) if at[i][0] - at[i - 1][0] >= 3), None)
stop = stop if stop is not None else next((t for i, (t, b) in enumerate(at) if i + 1 == len(at) or at[i + 1][0] - t >= 3), None)
print('player took %d MB in the first 30 s; stopped taking bytes (buffer full) at %s' % (in30 >> 20, '%.1f s' % stop if stop else 'never'))
def ticks(name):
    r = {}
    for l in open('%s/buffer-speed-%s.txt' % (out, name), errors='replace'):
        m = re.match(r'(\d+) \((.*)\) \S+ (.*)', l.strip())
        if not m: continue
        f = m.group(3).split()
        r[(m.group(1), m.group(2))] = int(f[11]) + int(f[12])
    return r
a, b = ticks('cpu0'), ticks('cpu1')
used = sorted(((b[k] - a.get(k, 0), k[1]) for k in b), reverse=True)
total = sum(u for u, n in used)
print('app CPU over 30 s: %d ticks (1 tick = 10 ms); busiest threads: %s' % (total, ', '.join('%s %d' % (n, u) for u, n in used[:8])))
gfx = open(out + '/buffer-speed-gfx.txt', errors='replace').read()
tf = re.search(r'Total frames rendered: (\d+)', gfx); jf = re.search(r'Janky frames: (\d+)', gfx)
print('UI frames drawn in 30 s: %s, janky %s; RenderThread ticks per UI frame %.2f' % (tf.group(1) if tf else '?', jf.group(1) if jf else '?',
      (dict((n, u) for u, n in used).get('RenderThread', 0) / max(1, int(tf.group(1)))) if tf else 0))
print('maker said: ' + ' | '.join(l.split(': ', 1)[-1].strip() for l in open(out + '/buffer-speed-log.txt') if 'ScrubMaker' in l)[:600])
PY
echo "test took $(( $(date +%s) - T0 )) s in all"
