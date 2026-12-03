#!/usr/bin/env bash
# Scrub pictures a stream says how to get (its "scrub" hint, marquee-server docs/plugins.md; ScrubImages). One 60 s
# film (7 spots, 10 s apart) and its pictures as JPEG files t0.jpg .. t60.jpg (512x288), all from scrub-maker.py's
# stand-in source; its stand-in Marquee server keeps what is sent. Three plays, read from the app's log and the stand-ins' log:
#   A1 play 1, hint {kind: images, url .../t{s}.jpg, every: 10}: each picture is fetched once, the stats rows go
#      "Partial | <n>/7 · <p>%" then "Active | 7/7 · 100%" (the rows' wording since #167), and the keyframe reader makes none
#   A2 play 1 ends with one PUT of the full set (7 pictures) to the server, which then serves it
#   A3 play 2, no hint, no server: the keyframe reader makes the pictures ("ScrubMaker: pictures"), no JPEG is fetched
#   A6 play 3, hint of an unknown kind: "skipped: unknown kind", rows "Not available | Not made: unknown kind", no JPEG fetched
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=60" -f lavfi -i "sine=frequency=440:duration=60" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 64k -movflags +faststart "$WORK/films/film.mp4" </dev/null &
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=512x288:rate=1:duration=7" -q:v 5 "$WORK/films/f%d.jpg" </dev/null &
wait
for i in 0 1 2 3 4 5 6; do mv "$WORK/films/f$((i + 1)).jpg" "$WORK/films/t$((i * 10)).jpg"; done
SLOG="$OUT/scrub-images-server.log"; : > "$SLOG"
python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "film ready in $(( $(date +%s) - T0 )) s"
lg() { $A logcat -d -v epoch -s ScrubMaker:D AndroidRuntime:E | grep -E "ScrubMaker|AndroidRuntime"; }
until_log() {
  local s; s=$(date +%s%3N)
  while [ $(( $(date +%s%3N) - s )) -lt $(( $2 * 1000 )) ]; do
    if lg | grep -Eq "$1"; then echo "  \"$1\" after $(( $(date +%s%3N) - s )) ms"; return 0; fi
    sleep 0.3
  done
  echo "  \"$1\" not seen in $2 s"; return 1
}
# $1 play, $2 "server" or "", $3 extra stream fields
play() {
  $A shell pm clear $P >/dev/null
  if [ -n "$2" ]; then
    $A shell am start -n $P/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
    sleep 2
  fi
  $A shell am force-stop $P; $A logcat -c
  echo "{\"t\": $(date +%s.%3N), \"what\": \"play\", \"n\": $1}" >> "$SLOG"
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/film.mp4\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"fn-images\",\"scrubTitle\":\"tt0000002\"$3}'" >/dev/null
}

echo "play 1: images hint, server"
play 1 server ',"scrub":{"kind":"images","url":"http://10.0.2.2:8096/t{s}.jpg","every":10}'
until_log "ScrubMaker: images upload" 40
sleep 1
lg > "$OUT/scrub-images-play1.txt"
curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8097/scrub/fn-images.bif > "$OUT/scrub-images-after.txt"

echo "play 2: no hint, no server"
play 2 "" ''
until_log "ScrubMaker: pictures [1-9]" 30
sleep 1
lg > "$OUT/scrub-images-play2.txt"

echo "play 3: unknown kind, no server"
play 3 "" ',"scrub":{"kind":"tiles","url":"http://10.0.2.2:8096/t{s}.jpg"}'
until_log "scrubbing rows: Not available \| Not made: unknown kind" 15
sleep 2
lg > "$OUT/scrub-images-play3.txt"
$A shell am force-stop $P

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-images-result.txt"
import json, re, sys
out = sys.argv[1]
def lines(n):
    return [l.split('ScrubMaker: ', 1)[1].strip() if 'ScrubMaker: ' in l else l.strip() for l in open('%s/scrub-images-play%d.txt' % (out, n), errors='replace')]
p1, p2, p3 = lines(1), lines(2), lines(3)
ev = [json.loads(l) for l in open(out + '/scrub-images-server.log') if l.strip()]
starts = [k for k, e in enumerate(ev) if e.get('what') == 'play'] + [len(ev)]
per = [ev[starts[i]:starts[i + 1]] for i in range(3)]
jpgs = [[e for e in p if e.get('what') == 'get' and e.get('file', '').endswith('.jpg')] for p in per]
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
for n, p in ((1, p1), (2, p2), (3, p3)):
    crash = [x for x in p if 'AndroidRuntime' in x]
    if crash: print('play %d crash: %s' % (n, ' | '.join(crash[:4])))
    print('play %d log: %s' % (n, ' | '.join(x for x in p if not x.startswith('read '))[:700]))
rows1 = [x[len('scrubbing rows: '):] for x in p1 if x.startswith('scrubbing rows: ')]
files1 = sorted(e['file'] for e in jpgs[0])
partial = [r for r in rows1 if re.match(r'^Partial \| \d+/7 · \d+%', r)]
check('A1', files1 == sorted('t%d.jpg' % s for s in range(0, 70, 10)) and bool(partial) and 'Active | 7/7 · 100%' in rows1
      and not any(x.startswith('pictures ') for x in p1),
      'JPEGs fetched %s; rows %s' % (files1, rows1))
puts = [e for e in per[0] if e.get('what') == 'server' and e.get('method') == 'PUT' and not e.get('part')]
after = open(out + '/scrub-images-after.txt').read().strip()
check('A2', len(puts) == 1 and puts[0].get('magic') and puts[0].get('count') == 7 and after == '200',
      'full PUTs %s; server GET after: %s' % ([(e.get('count'), e.get('bytes')) for e in puts], after))
check('A3', any(re.match(r'pictures [1-9]', x) for x in p2) and not jpgs[1] and not any(x.startswith('images') for x in p2),
      'keyframe reader: %s; JPEGs fetched: %d' % ([x for x in p2 if x.startswith('pictures ')][:2], len(jpgs[1])))
rows3 = [x[len('scrubbing rows: '):] for x in p3 if x.startswith('scrubbing rows: ')]
check('A6', 'skipped: unknown kind' in p3 and 'Not available | Not made: unknown kind' in rows3 and not jpgs[2],
      'rows %s; JPEGs fetched: %d' % (rows3, len(jpgs[2])))
sys.exit(1 if fail else 0)
PY
r=$?
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $r
