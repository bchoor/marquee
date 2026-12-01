#!/usr/bin/env bash
# What the stats panel's Previews row says about the scrub pictures this TV makes (the row is logged each time its
# wording changes, tag ScrubMaker "previews row: …"). Three short plays, about 50 s:
#   N1 while the maker waits for playback's buffer the row reads "Waiting for buffer"
#   N2 while it makes them the row reads "<n> frames (<p>%)"
#   N3 a film it does not make them for (HLS) reads "Not made: <the reason the log gives>"
#   N4 a film it cannot make them for (a codec it does not read) reads "Failed: <the reason the log gives>"
#   N5 the wait is in the log: "waiting: buffer <x> ms of <y>" before the maker is let in
# The stand-in source and server are scrub-maker.sh's.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=640x360:rate=10:duration=180,noise=alls=40" -f lavfi -i "sine=frequency=440:duration=180" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 96k -movflags +faststart "$WORK/films/film.mp4" </dev/null
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=90" -f lavfi -i "sine=frequency=440:duration=90" \
  -c:v mpeg4 -g 20 -q:v 8 -c:a aac -b:a 64k -movflags +faststart "$WORK/films/old.mp4" </dev/null
SLOG="$OUT/scrub-maker-stats-server.log"; : > "$SLOG"
python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "films ready in $(( $(date +%s) - T0 )) s"
T1=$(date +%s)
$A shell pm clear $P >/dev/null
lg() { $A logcat -d -v epoch -s ScrubMaker:I AndroidRuntime:E | grep -E "ScrubMaker|AndroidRuntime"; }
until_log() {
  local s; s=$(date +%s%3N)
  while [ $(( $(date +%s%3N) - s )) -lt $(( $2 * 1000 )) ]; do
    if lg | grep -Eq "$1"; then echo "  \"$1\" after $(( $(date +%s%3N) - s )) ms"; return 0; fi
    sleep 0.5
  done
  echo "  \"$1\" not seen in $2 s"; return 1
}
play() { # <file> <key> <what to wait for> <seconds> <log name>
  $A shell am force-stop $P; $A logcat -c
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/$1\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"$2\",\"scrubTitle\":\"Scrub test $2\"}'" >/dev/null
  until_log "$3" "$4"
  lg > "$OUT/scrub-maker-stats-$5.txt"
}
$A shell am start -n $P/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
sleep 3
play film.mp4 fn-stats "previews row: [0-9]+ frames \(|ScrubMaker: (cannot|failed)" 40 made
if ! grep -q "previews row" "$OUT/scrub-maker-stats-made.txt"; then
  # an app that does not log the row (the "before" build): nothing here can pass, and waiting would only spend the clock
  for c in N1 N2 N3 N4 N5; do echo "FAIL $c: this build does not say what the Previews row reads (no \"previews row\" log line)"; done | tee "$OUT/scrub-maker-stats-result.txt"
  echo "test took $(( $(date +%s) - T0 )) s in all"
  exit 1
fi
play film.m3u8 fn-hls "previews row: Not made" 8 hls
play old.mp4 fn-old "previews row: Failed|previews row: [0-9]+ frames" 30 old
echo "plays took $(( $(date +%s) - T1 )) s (films $(( T1 - T0 )) s)"

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-maker-stats-result.txt"
import re, sys
out = sys.argv[1]
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
def said(name):
    rows = []
    for l in open('%s/scrub-maker-stats-%s.txt' % (out, name), errors='replace'):
        m = LINE.match(l.rstrip('\n'))
        if m and m.group(3) == 'ScrubMaker': rows.append(m.group(4))
        if m and m.group(3) == 'AndroidRuntime': rows.append('CRASH ' + m.group(4))
    return rows
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
def rows_of(lines): return [x[len('previews row: '):] for x in lines if x.startswith('previews row: ')]
def at(lines, start): return next((i for i, x in enumerate(lines) if x.startswith(start)), -1)

made = said('made'); row = rows_of(made)
print('MP4 play, the log: ' + ' | '.join(made)[:1200])
work = next((i for i, r in enumerate(row) if re.fullmatch(r'\d+ frames \(\d+%\)', r)), -1)
check('N1', 'Waiting for buffer' in row and (work < 0 or row.index('Waiting for buffer') < work), 'rows in order: ' + ' > '.join(row))
check('N2', work >= 0, 'the row while making: ' + (row[work] if work >= 0 else 'never'))
wait, free = at(made, 'waiting: buffer '), at(made, 'free: ')
check('N5', wait >= 0 and bool(re.match(r'waiting: buffer \d+ ms of \d+', made[wait])) and (free < 0 or wait < free),
      (made[wait] if wait >= 0 else 'no waiting line') + '; let in: ' + (made[free] if free >= 0 else 'not in this play'))

hls = said('hls'); row = rows_of(hls)
why = next((x[len('skipped: '):] for x in hls if x.startswith('skipped: ')), None)
check('N3', bool(why) and row == ['Not made: ' + why], 'log "skipped: %s", rows: %s' % (why, ' > '.join(row) or 'none'))

old = said('old'); row = rows_of(old)
why = next((x[len('cannot: '):] for x in old if x.startswith('cannot: ')), None)
check('N4', bool(why) and bool(row) and row[-1] == 'Failed: ' + why, 'log "cannot: %s", rows: %s' % (why, ' > '.join(row) or 'none'))
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
