#!/usr/bin/env bash
# Scrub pictures kept across plays (part sets on the Marquee server). Three plays of one 6 min film (320x180, a
# keyframe every 2 s, 37 spots), read from the app's log and the stand-in server's log (scrub-maker.py):
#   C1 play 1 is closed part way: within 5 s the server holds a part set with every picture the app had made
#   C2 while making, the pictures made so far go to the server on the timer (the test shortens it to 3 s with the
#      debug-only scrubPartMs), and never when no new picture was made since the last send
#   C3 play 2, fresh app data (another TV): the part set is loaded and shown within 5 s of the play starting, before
#      playback's buffer is full, the stats say "Partial | <n>/<total> frames · <p>% · waiting for buffer", and only the missing spots
#      are decoded (decoded = spots - loaded). The source is slowed to 120 KB/s (the film is 39 KB/s) so the buffer takes about 15 s to fill (plays 1 and 2; play 3 runs at full speed).
#   C4 play 2 finishes: one full PUT, after which the server serves the full set and no part set
#   C6 play 3, no Marquee server: no request reaches the server, and no part set is sent or asked for
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=360" -f lavfi -i "sine=frequency=440:duration=360" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 64k -movflags +faststart "$WORK/films/film.mp4" </dev/null
SLOG="$OUT/scrub-resume-server.log"; : > "$SLOG"
echo 120000 > "$WORK/rate"
SOURCE_RATE_FILE="$WORK/rate" python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "film ready in $(( $(date +%s) - T0 )) s"
$A shell setprop log.tag.ScrubMaker DEBUG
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
  $A shell date +%s.%N > "$OUT/scrub-resume-start$1.txt"
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/film.mp4\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"fn-resume\",\"scrubTitle\":\"tt0000001\"$3}'" >/dev/null
}

T1=$(date +%s)
echo "play 1: server, closed part way"
play 1 server ',"scrubPartMs":3000'
if ! until_log "ScrubMaker: part sent \(minute\)" 40; then
  lg > "$OUT/scrub-resume-play1.txt"
  for c in C1 C2 C3 C4 C6; do echo "FAIL $c: no part set was sent in play 1"; done | tee "$OUT/scrub-resume-result.txt"
  echo "maker said: $(grep -o 'ScrubMaker: .*' "$OUT/scrub-resume-play1.txt" | tail -8 | tr '\n' '|')"
  echo "test took $(( $(date +%s) - T0 )) s in all"; exit 1
fi
until_log "ScrubMaker: pictures (1[2-9]|2[0-9])/" 20
echo "{\"t\": $(date +%s.%3N), \"what\": \"closed\"}" >> "$SLOG"
$A shell input keyevent 4
until_log "ScrubMaker: part sent \(close\)" 5
sleep 1
lg > "$OUT/scrub-resume-play1.txt"
echo "play 1 took $(( $(date +%s) - T1 )) s"

T2=$(date +%s)
echo "play 2: server, fresh app data"
play 2 server ''
until_log "ScrubMaker: upload" 45
lg > "$OUT/scrub-resume-play2.txt"
curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8097/scrub/fn-resume.part.bif > "$OUT/scrub-resume-after-part.txt"
curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8097/scrub/fn-resume.bif > "$OUT/scrub-resume-after-full.txt"
echo "play 2 took $(( $(date +%s) - T2 )) s"

T3=$(date +%s)
echo "play 3: no server"
echo 4194304 > "$WORK/rate"  # play 3 only needs a picture made: full speed
play 3 "" ''
until_log "ScrubMaker: pictures [1-9]" 30
sleep 3
lg > "$OUT/scrub-resume-play3.txt"
$A shell am force-stop $P
echo "play 3 took $(( $(date +%s) - T3 )) s"

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-resume-result.txt"
import json, re, sys
out = sys.argv[1]
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
def rows(n):
    r = []
    for l in open('%s/scrub-resume-play%d.txt' % (out, n), errors='replace'):
        m = LINE.match(l.rstrip('\n'))
        if m: r.append((float(m.group(1)), m.group(3), m.group(4)))
    return r
p1, p2, p3 = rows(1), rows(2), rows(3)
ev = [json.loads(l) for l in open(out + '/scrub-resume-server.log') if l.strip()]
def between(a, b):
    i = next(k for k, e in enumerate(ev) if e.get('what') == 'play' and e['n'] == a)
    j = next((k for k, e in enumerate(ev) if e.get('what') == 'play' and e['n'] == b), len(ev))
    return [e for e in ev[i:j] if e.get('what') == 'server']
s1, s2, s3 = between(1, 2), between(2, 3), between(3, 99)
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
for n, r in ((1, p1), (2, p2), (3, p3)):
    crash = [x for t, tag, x in r if tag == 'AndroidRuntime']
    if crash: print('play %d crash: %s' % (n, ' | '.join(crash[:4])))
    print('play %d maker: %s' % (n, ' | '.join(x for t, tag, x in r if tag == 'ScrubMaker' and not x.startswith('read '))[:900]))
SENT = re.compile(r'part sent \((\w+)\): (\d+), (\d+) of (\d+) pictures')
sent1 = [(t, SENT.search(x)) for t, tag, x in p1 if SENT.search(x)]
closed = next(e['t'] for e in ev if e.get('what') == 'closed') if any(e.get('what') == 'closed' for e in ev) else None
puts1 = [e for e in s1 if e['method'] == 'PUT' and e.get('part')]
last_close = next((m for t, m in reversed(sent1) if m.group(1) == 'close'), None)
close_put = [e for e in puts1 if closed and e['t'] >= closed]
PICS = re.compile(r'pictures (\d+)/(\d+)')
had = max([int(PICS.search(x).group(1)) for t, tag, x in p1 if PICS.search(x)] + [0])
check('C1', bool(last_close and close_put and close_put[-1]['t'] - closed <= 5 and close_put[-1]['pictures'] == int(last_close.group(3)) and last_close.group(2) == '200'),
      'closed at +0 s; %s; server got %s' % ('app sent %s of %s on close' % (last_close.group(3), last_close.group(4)) if last_close else 'no send on close',
       ', '.join('%d pictures %.1f s after' % (e['pictures'], e['t'] - closed) for e in close_put) or 'nothing after the close'))
timer = [m for t, m in sent1 if m.group(1) == 'minute']
counts = [e['pictures'] for e in puts1]
check('C2', len(timer) >= 1 and all(b > a for a, b in zip(counts, counts[1:])),
      '%d timed sends before the close; part PUTs carried %s pictures (each more than the last)' % (len(timer), counts))
RES = re.compile(r'resumed: (\d+) of (\d+) pictures')
res = next(((t, RES.search(x)) for t, tag, x in p2 if RES.search(x)), None)
# playback's buffer is full when the gate first lets the maker read the film
free = next((t for t, tag, x in p2 if x.startswith('free:')), None)
start2 = float(open(out + '/scrub-resume-start2.txt').read().strip())
row = next((x for t, tag, x in p2 if x.startswith('scrubbing rows: Partial') and 'waiting for buffer' in x), None)
MADE = re.compile(r'made (\d+) pictures, (\d+) came from an earlier play')
made = next((MADE.search(x) for t, tag, x in p2 if MADE.search(x)), None)
final = next((PICS.search(x) for t, tag, x in reversed(p2) if 'final' in x and PICS.search(x)), None)
got = [e for e in s2 if e['method'] == 'GET' and e.get('part')]
spots = int(final.group(2)) if final else 0
rm = res[1] if res else None
check('C3', bool(rm and got and int(rm.group(1)) == got[0]['pictures'] and int(rm.group(1)) > 0 and free is not None and res[0] < free
                 and res[0] - start2 <= 5 and row and made and int(made.group(1)) == spots - int(made.group(2)) and int(made.group(2)) == int(rm.group(1))),
      ('loaded %s of %s (server sent %s) %.1f s after the play started, %s the buffer was full (%s); row "%s"; ' % (
          rm.group(1), rm.group(2), got[0]['pictures'] if got else '-', res[0] - start2,
          'before' if free is not None and res[0] < free else 'NOT before', '%.1f s' % (free - start2) if free else 'never', row[len('scrubbing rows: '):] if row else 'none') if res else 'nothing loaded; ')
      + ('decoded %s, loaded %s, spots %d' % (made.group(1), made.group(2), spots) if made else 'no "made" line'))
full = [e for e in s2 if e['method'] == 'PUT' and not e.get('part')]
ap = open(out + '/scrub-resume-after-part.txt').read().strip()
af = open(out + '/scrub-resume-after-full.txt').read().strip()
check('C4', len(full) == 1 and full[0]['path'] == '/scrub/fn-resume.bif' and bool(final) and full[0]['count'] == spots and ap == '404' and af == '200',
      '%d full PUT%s; after it the part set answers %s and the full set %s' % (len(full), ' of %d pictures' % full[0]['count'] if full else '', ap, af))
parts3 = [x for t, tag, x in p3 if 'part sent' in x or 'resumed' in x]
made3 = any(PICS.search(x) for t, tag, x in p3)
check('C6', made3 and not s3 and not parts3, 'pictures made: %s; server requests during play 3: %d; part lines: %d' % (made3, len(s3), len(parts3)))
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
