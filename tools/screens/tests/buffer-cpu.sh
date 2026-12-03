#!/usr/bin/env bash
# Where the app's CPU goes while a film's buffer fills (Bikram, 2026-12-03: ~22% of 4 cores on the Sony for the first
# 1-2 minutes of a film, no scrubbing). One play of an MKV (H.264 ~6 MB a second, like the Sony's 46 Mbps film) from
# a stand-in source capped at 12 MB/s (the Sony's ~100 Mbps link), measured for the first 15 s of filling:
#   B1  CPU ticks per app thread over the 15 s (/proc/<pid>/task/*/stat)
#   B2  a simpleperf profile of the whole app over the same 15 s: share per thread, then the hottest functions of
#       the player's loader thread and of the main thread, with children (what each of our methods costs in all)
# The Test workflow runs it on this build and on .before-ref's build, so the two can be read side by side.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=1280x720:rate=24:duration=40,noise=alls=40:allf=t" -f lavfi -i "sine=frequency=440:duration=40" \
  -c:v libx264 -preset ultrafast -g 48 -keyint_min 48 -b:v 48M -maxrate 48M -bufsize 96M -pix_fmt yuv420p -c:a aac -b:a 128k "$WORK/films/big.mkv" </dev/null
SIZE=$(stat -c %s "$WORK/films/big.mkv")
echo "film: $SIZE bytes for 40 s = $(( SIZE / 40 / 1048576 )) MB/s, made in $(( $(date +%s) - T0 )) s"
SLOG="$OUT/buffer-cpu-server.log"; : > "$SLOG"
SOURCE_BYTES_PER_S=$(( 12 << 20 )) python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
$A shell pm clear $P >/dev/null
$A shell am start -n $P/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
sleep 3
$A shell am force-stop $P; $A logcat -c
cpu() { local pid; pid=$($A shell pidof $P | tr -d '\r'); [ -n "$pid" ] && $A shell "for f in /proc/$pid/task/*/stat; do cat \$f; echo; done" 2>/dev/null; }
$A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
  --es stream "'{\"url\":\"http://10.0.2.2:8096/big.mkv\",\"title\":\"Buffer test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"fn-cpu\",\"scrubTitle\":\"Buffer test\"}'" >/dev/null
sleep 1
PID=$($A shell pidof $P | tr -d '\r')
echo "app pid $PID"
cpu > "$OUT/buffer-cpu-cpu0.txt"
$A shell "simpleperf record --app $P -g -f 1000 --duration 15 -o /data/local/tmp/perf.data" > "$OUT/buffer-cpu-record.txt" 2>&1
cpu > "$OUT/buffer-cpu-cpu1.txt"
$A logcat -d -s ScrubMaker:I SourceReads:I MarqueeScrub:I AndroidRuntime:E ExoPlayerImpl:E MarqueeExit:I ActivityTaskManager:I > "$OUT/buffer-cpu-log.txt"
$A shell am force-stop $P
$A shell "simpleperf report -i /data/local/tmp/perf.data --sort comm --percent-limit 1" > "$OUT/buffer-cpu-threads.txt" 2>&1
$A shell "simpleperf report -i /data/local/tmp/perf.data --comms ExoPlayer:Loade --children --sort symbol --percent-limit 2" > "$OUT/buffer-cpu-loader.txt" 2>&1
$A shell "simpleperf report -i /data/local/tmp/perf.data --comms .bchoor.marquee --children --sort symbol --percent-limit 2" > "$OUT/buffer-cpu-main.txt" 2>&1
$A shell "simpleperf report -i /data/local/tmp/perf.data --children --sort comm,symbol --percent-limit 1" > "$OUT/buffer-cpu-all.txt" 2>&1
python3 - "$OUT" <<'PY' | tee "$OUT/buffer-cpu-result.txt"
import json, re, sys, collections
out = sys.argv[1]
ev = [json.loads(l) for l in open(out + '/buffer-cpu-server.log') if l.strip()]
sent = collections.defaultdict(int)
for e in ev:
    if e.get('what') == 'sent' and e.get('file') == 'big.mkv': sent[e['conn']] = e['sent']
print('B1 source sent %d MB in all' % (sum(sent.values()) >> 20))
def ticks(name):
    r = {}
    for l in open('%s/buffer-cpu-%s.txt' % (out, name), errors='replace'):
        m = re.match(r'(\d+) \((.*)\) \S+ (.*)', l.strip())
        if m: f = m.group(3).split(); r[(m.group(1), m.group(2))] = int(f[11]) + int(f[12])
    return r
a, b = ticks('cpu0'), ticks('cpu1')
used = sorted(((b[k] - a.get(k, 0), k[1]) for k in b), reverse=True)
print('B1 app CPU over 15 s: %d ticks (10 ms each); threads: %s' % (sum(u for u, n in used), ', '.join('%s %d' % (n, u) for u, n in used[:10])))
for f in ('record', 'log', 'threads', 'loader', 'main'):
    print('---- B2 %s' % f)
    for l in open('%s/buffer-cpu-%s.txt' % (out, f), errors='replace').read().splitlines()[:45]: print(l)
PY
echo "test took $(( $(date +%s) - T0 )) s in all"
