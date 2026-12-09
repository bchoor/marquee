#!/usr/bin/env bash
# The MP4 half of scrub-maker.sh on its own (one play, about 30 s), for a change that only touches how an MP4 is read:
#   A1 the first pictures of an MP4 are in within 60 s of the play starting
#   A4 scrub reads are at most 2x the keyframes' bytes; and no read asks the source for "the rest of the film"
#   A6 the finished set is sent to the Marquee server with exactly one PUT, a BIF with the count the app logged
# The film and the stand-in source and server are scrub-maker.sh's (a 3 min H.264 MP4, a keyframe every 2 s).
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=dev.icaruslab.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=640x360:rate=10:duration=180,noise=alls=40" -f lavfi -i "sine=frequency=440:duration=180" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 96k -movflags +faststart "$WORK/films/film.mp4" </dev/null
SLOG="$OUT/scrub-maker-mp4-server.log"; : > "$SLOG"
python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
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
    sleep 0.5
  done
  echo "  \"$1\" not seen in $2 s"; return 1
}
$A shell am start -n $P/dev.icaruslab.marquee.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
sleep 3
$A shell am force-stop $P; $A logcat -c
$A shell date +%s.%N > "$OUT/scrub-maker-mp4-start.txt"
$A shell am start -n $P/dev.icaruslab.marquee.PlayerActivity \
  --es stream "'{\"url\":\"http://10.0.2.2:8096/film.mp4\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"fn-made\",\"scrubTitle\":\"Scrub test\"}'" >/dev/null
if ! until_log "ScrubMaker" 12; then
  # an app without the maker (the "before" build): nothing here can pass, and waiting would only spend the clock
  for c in A1 A4 A6; do echo "FAIL $c: this build has no scrub maker (no ScrubMaker log line 12 s into the play)"; done | tee "$OUT/scrub-maker-mp4-result.txt"
  echo "test took $(( $(date +%s) - T0 )) s in all"
  exit 1
fi
until_log "ScrubMaker: upload" 60
lg > "$OUT/scrub-maker-mp4-play.txt"
echo "play took $(( $(date +%s) - T1 )) s (film $(( T1 - T0 )) s)"

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-maker-mp4-result.txt"
import json, re, sys
out = sys.argv[1]
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
rows = []
for l in open(out + '/scrub-maker-mp4-play.txt', errors='replace'):
    m = LINE.match(l.rstrip('\n'))
    if m: rows.append((float(m.group(1)), m.group(3), m.group(4)))
server = [json.loads(l) for l in open(out + '/scrub-maker-mp4-server.log') if l.strip()]
start = float(open(out + '/scrub-maker-mp4-start.txt').read().strip())
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
crash = [x for t, tag, x in rows if tag == 'AndroidRuntime']
if crash: print('crash: ' + ' | '.join(crash[:6]))
print('the maker said: ' + (' | '.join(x for t, tag, x in rows if tag == 'ScrubMaker' and not x.startswith('read '))[:1500] or 'nothing'))
PICS = re.compile(r'pictures (\d+)/(\d+)( final)?, scrub read (\d+) bytes in (\d+) opens, keyframes (\d+) bytes, index (\d+) bytes')
pics = [(t, PICS.match(x)) for t, tag, x in rows if tag == 'ScrubMaker' and PICS.match(x)]

first = pics[0] if pics else None
check('A1', bool(first and first[0] - start <= 60 and int(first[1].group(1)) > 0 and not crash),
      'first pictures: %s' % ('%s/%s after %.1f s' % (first[1].group(1), first[1].group(2), first[0] - start) if first else 'none'))

final = next((m for t, m in reversed(pics) if m.group(3)), None)
# "read <where>+<how much>": -1 is "from here to the end of the film"
asks = [re.match(r'read (\d+)\+(-?\d+)', x) for t, tag, x in rows if tag == 'ScrubMaker' and x.startswith('read ')]
asks = [int(m.group(2)) for m in asks if m]
open_ended = sum(1 for a in asks if a < 0)
ratio = int(final.group(4)) / max(1, int(final.group(6))) if final else 0
check('A4', bool(final and ratio <= 2 and asks and open_ended == 0),
      ('read %s bytes in %s opens for %s bytes of keyframes (%.2fx), index %s, %s/%s pictures' % (
          final.group(4), final.group(5), final.group(6), ratio, final.group(7), final.group(1), final.group(2)) if final else 'no final set')
      + '; %d reads asked of the source, %d of them without an end, the largest ask %d bytes' % (len(asks), open_ended, max(asks) if asks else 0))

puts = [e for e in server if e['what'] == 'server' and e['method'] == 'PUT']
up = next((re.match(r'upload: (\d+), (\d+) pictures', x) for t, tag, x in rows if tag == 'ScrubMaker' and x.startswith('upload:')), None)
check('A6', len(puts) == 1 and puts[0]['path'] == '/scrub/fn-made.bif' and puts[0]['magic'] and bool(up) and up.group(1) == '200' and int(up.group(2)) == puts[0]['count'],
      '%d PUT%s; the app logged %s' % (len(puts), (' of %d bytes to %s, BIF %s, %d pictures' % (puts[0]['bytes'], puts[0]['path'], puts[0]['magic'], puts[0]['count'])) if puts else '',
                                        'upload %s, %s pictures' % (up.group(1), up.group(2)) if up else 'no upload'))
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
