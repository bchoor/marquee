#!/usr/bin/env bash
# Stats > Connection > Thumbnail Scrubbing: its Status and Progress rows, read from the log (tag ScrubMaker logs
# "scrubbing rows: <Status> | <Progress>" each time their wording changes). Four plays of stand-in films:
#   S1 no server, nothing yet:      "Not available | 0/37 · 0% · waiting for buffer"
#   S2 saved part, buffer filling:  "Partial | 20/37 · 54% · waiting for buffer", before playback's buffer is full
#   S3 making:                      "Partial | <n>/37 · <p>%"
#   S4 complete:                    "Active | 37/37 · 100%"
#   S5 skipped (an HLS stream):     "Not available | Not made: <the reason the log gives>"
#   S6 failed (a codec it cannot read): "Not available | Failed: <the reason the log gives>"
# The stand-in source and server are scrub-maker.py's. The part set of S2 is handed to the stand-in server first.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$WORK/jpg" "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=360" -f lavfi -i "sine=frequency=440:duration=360" \
  -c:v libx264 -preset ultrafast -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 64k -movflags +faststart "$WORK/films/film.mp4" </dev/null &
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=10:duration=90" -f lavfi -i "sine=frequency=440:duration=90" \
  -c:v mpeg4 -g 20 -q:v 8 -c:a aac -b:a 64k -movflags +faststart "$WORK/films/old.mp4" </dev/null &
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=320x180:rate=1:duration=20" -q:v 5 "$WORK/jpg/%02d.jpg" </dev/null &
wait
echo 4194304 > "$WORK/rate"
SLOG="$OUT/scrub-maker-stats-server.log"; : > "$SLOG"
SOURCE_RATE_FILE="$WORK/rate" python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
# S2's part set: spots 0 to 19 of 37 (10 s apart) have a picture, the rest are empty entries
python3 - "$WORK/jpg" "$WORK/part.bif" <<'PY'
import os, struct, sys
d, out = sys.argv[1], sys.argv[2]
pics = [open(os.path.join(d, n), 'rb').read() for n in sorted(os.listdir(d))][:20] + [b''] * 17
head = b'\x89BIF\r\n\x1a\n' + struct.pack('<III', 0, len(pics), 10000)
head += b'\0' * (64 - len(head))
at, idx = 64 + 8 * (len(pics) + 1), b''
for i, p in enumerate(pics):
    idx += struct.pack('<II', i, at); at += len(p)
idx += struct.pack('<II', 0xFFFFFFFF, at)
open(out, 'wb').write(head + idx + b''.join(pics))
PY
sleep 1
echo "part set PUT: $(curl -s -o /dev/null -w '%{http_code}' -X PUT --data-binary @"$WORK/part.bif" 'http://127.0.0.1:8097/scrub/fn-stats-b.part.bif?title=tt0000002&durationMs=360000')"
echo "films ready in $(( $(date +%s) - T0 )) s"
T1=$(date +%s)
$A shell setprop log.tag.ScrubMaker DEBUG
$A shell pm clear $P >/dev/null
lg() { $A logcat -d -v epoch -s ScrubMaker:I AndroidRuntime:E | grep -E "ScrubMaker|AndroidRuntime"; }
until_log() {
  local s; s=$(date +%s%3N)
  while [ $(( $(date +%s%3N) - s )) -lt $(( $2 * 1000 )) ]; do
    if lg | grep -Eq "$1"; then echo "  \"$1\" after $(( $(date +%s%3N) - s )) ms"; return 0; fi
    sleep 0.4
  done
  echo "  \"$1\" not seen in $2 s"; return 1
}
play() { # <file> <key> <what to wait for> <seconds> <log name>
  $A shell am force-stop $P; $A logcat -c
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/$1\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"$2\",\"scrubTitle\":\"tt0000002\"}'" >/dev/null
  until_log "$3" "$4"
  lg > "$OUT/scrub-maker-stats-$5.txt"
}
# no server yet: S1 then S3, S5, S6
play film.mp4 fn-stats-a "scrubbing rows: Partial \| [0-9]+/[0-9]+ · [0-9]+%$|ScrubMaker: (cannot|failed)" 25 a
# the stats panel open on this build, for the before/after comparison (the "before" job runs main's app)
printf 'stats-panel: STATSBTN OK WAIT2\n' > "$WORK/stats.txt"
OUT="$OUT/stats-panel" bash "$HERE/../capture.sh" "$WORK/stats.txt" >/dev/null 2>&1; ls "$OUT/stats-panel" 2>/dev/null | tr '\n' ' '; echo
play film.m3u8 fn-hls "scrubbing rows: Not available \| Not made" 8 hls
play old.mp4 fn-old "scrubbing rows: .*Failed" 20 old
# with the server, the source slowed so the buffer takes a while: S2 then S4
$A shell am start -n $P/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
sleep 2
echo 120000 > "$WORK/rate"
play film.mp4 fn-stats-b "scrubbing rows: Active|ScrubMaker: (cannot|failed)" 40 b
$A shell am force-stop $P
echo "plays took $(( $(date +%s) - T1 )) s"

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-maker-stats-result.txt"
import re, sys
out = sys.argv[1]
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
def said(name):
    rows = []
    for l in open('%s/scrub-maker-stats-%s.txt' % (out, name), encoding='utf-8', errors='replace'):
        m = LINE.match(l.rstrip('\n'))
        if m and m.group(3) == 'ScrubMaker': rows.append(m.group(4))
        if m and m.group(3) == 'AndroidRuntime': rows.append('CRASH ' + m.group(4))
    return rows
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
def rows_of(lines): return [x[len('scrubbing rows: '):] for x in lines if x.startswith('scrubbing rows: ')]
for n in ('a', 'hls', 'old', 'b'):
    print('play %s rows: %s' % (n, ' > '.join(rows_of(said(n))) or 'none'))
a = rows_of(said('a'))
s1 = [x for x in a if x != 'Not available | 0 · 0% · waiting for buffer'][:1]   # the length may not be known on the first tick
check('S1', bool(s1) and s1[0] == 'Not available | 0/37 · 0% · waiting for buffer', 'first row with the length: ' + (s1[0] if s1 else 'none'))
mk = next((r for r in a if re.fullmatch(r'Partial \| \d+/37 · \d+%', r)), None)
check('S3', mk is not None, 'row while making: ' + (mk or 'never'))
b = said('b'); rb = rows_of(b)
s2 = next((i for i, x in enumerate(b) if x == 'scrubbing rows: Partial | 20/37 · 54% · waiting for buffer'), -1)
free = next((i for i, x in enumerate(b) if x.startswith('free:')), -1)
check('S2', s2 >= 0 and (free < 0 or s2 < free), 'row "%s", %s the buffer was full' % (b[s2][len('scrubbing rows: '):] if s2 >= 0 else 'never', 'before' if s2 >= 0 and (free < 0 or s2 < free) else 'not before'))
check('S4', bool(rb) and rb[-1] == 'Active | 37/37 · 100%', 'last row: ' + (rb[-1] if rb else 'none'))
hls = said('hls'); rh = rows_of(hls)
why = next((x[len('skipped: '):] for x in hls if x.startswith('skipped: ')), None)
check('S5', bool(why) and rh == ['Not available | Not made: ' + why], 'log "skipped: %s", rows: %s' % (why, ' > '.join(rh) or 'none'))
old = said('old'); ro = rows_of(old)
why = next((x[len('cannot: '):] for x in old if x.startswith('cannot: ')), None)
check('S6', bool(why) and bool(ro) and ro[-1] == 'Not available | Failed: ' + why, 'log "cannot: %s", rows: %s' % (why, ' > '.join(ro) or 'none'))
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
