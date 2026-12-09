#!/usr/bin/env bash
# Scrub pictures made on the TV (ScrubMaker, SourceReads). Nine checks in one emulator run, read from the app's
# log (tags ScrubMaker, MarqueeScrub) and from the stand-in servers' log (scrub-maker.py):
#   A1 pictures within 60 s, an MKV and an MP4 film, no Marquee server for the MKV; the scrub card shows one
#   A2 the source never has more than 2 connections open (1 playback, 1 scrub)
#   A3 a seek while pictures are being made: the scrub read in flight is cut within 200 ms, and none starts
#      until the buffer is back at Load ahead
#   A4 scrub reads take at most 2x the bytes of the keyframes themselves
#   A5 the Marquee server already has the pictures: they are used, 0 scrub reads of the film
#   A6 a finished set goes to the Marquee server in exactly one PUT /scrub/<key>.bif, a BIF with the logged count
#   A7 the scrub card, screenshot for the before/after comparison (scrub-maker-card.png)
#   D1 the Marquee server is only ever asked for a set it holds (GET with make=0 and no film address) and sent
#      finished sets (PUT): never a request that could start a job there, never a DELETE
#   D2 a film this TV cannot make pictures for (an MKV in a codec the maker does not take) plays, its scrub card
#      has no picture, and the server hears nothing beyond the one make=0 ask
#      (a film without Cues cannot be scrubbed at all, so it has no card to look at: hence the codec)
# Three plays of a 3 min film (640x360, a keyframe every 2 s of about 170 KB, sound): 1 MKV (HEVC), no server;
# 2 MP4 (H.264) with the server, which has no pictures; 3 MP4 with the server, which has them; 4 an MPEG-4 Part 2 MKV
# (1 min), with the server, which has no pictures for it.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=dev.icaruslab.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$WORK/frames" "$OUT"
T0=$(date +%s)
SRC="testsrc2=size=640x360:rate=10:duration=180,noise=alls=40"
ffmpeg -loglevel error -f lavfi -i "$SRC" -f lavfi -i "sine=frequency=440:duration=180" -c:v libx265 -preset ultrafast \
  -x265-params "keyint=20:min-keyint=20:log-level=error" -qp 24 -pix_fmt yuv420p -c:a aac -b:a 96k "$WORK/films/film.mkv" </dev/null &
# play 4's film: a codec the maker does not take (MPEG-4 Part 2), which the player plays and seeks like any other
ffmpeg -loglevel error -f lavfi -i "testsrc2=size=640x360:rate=10:duration=60" -f lavfi -i "sine=frequency=440:duration=60" -c:v mpeg4 -g 20 -q:v 5 \
  -c:a aac -b:a 96k "$WORK/films/other.mkv" </dev/null &
ffmpeg -loglevel error -f lavfi -i "$SRC" -f lavfi -i "sine=frequency=440:duration=180" -c:v libx264 -preset ultrafast \
  -g 20 -keyint_min 20 -qp 24 -pix_fmt yuv420p -c:a aac -b:a 96k -movflags +faststart "$WORK/films/film.mp4" </dev/null
# the pictures the Marquee server "already has" for play 3: one every 10 s, as a BIF
ffmpeg -loglevel error -i "$WORK/films/film.mp4" -vf "select=not(mod(n\,100)),scale=320:180" -vsync vfr -q:v 5 "$WORK/frames/%05d.jpg" </dev/null
python3 - "$WORK/frames" "$WORK/bifs/fn-seeded.bif" <<'PY'
import os, struct, sys
pics = [open(os.path.join(sys.argv[1], f), 'rb').read() for f in sorted(os.listdir(sys.argv[1]))]
at = 64 + (len(pics) + 1) * 8
index = b''
for i, p in enumerate(pics):
    index += struct.pack('<II', i, at); at += len(p)
index += struct.pack('<II', 0xFFFFFFFF, at)
open(sys.argv[2], 'wb').write(b'\x89BIF\r\n\x1a\n' + struct.pack('<III', 0, len(pics), 10000) + bytes(44) + index + b''.join(pics))
PY
wait
SLOG="$OUT/scrub-maker-server.log"; : > "$SLOG"
python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "films ready in $(( $(date +%s) - T0 )) s: $(ls -l "$WORK/films" | awk 'NR>1{print $9, $5}' | tr '\n' ' ')"
T1=$(date +%s)
$A shell setprop log.tag.ScrubMaker DEBUG
$A shell pm clear $P >/dev/null
lg() { $A logcat -d -v epoch -s ScrubMaker:D MarqueeScrub:D AndroidRuntime:E | grep -E "ScrubMaker|MarqueeScrub|AndroidRuntime"; }
# waits until the app's log has a line matching $1, at most $2 s; says how long it took
until_log() {
  local s; s=$(date +%s%3N)
  while [ $(( $(date +%s%3N) - s )) -lt $(( $2 * 1000 )) ]; do
    if lg | grep -Eq "$1"; then echo "  \"$1\" after $(( $(date +%s%3N) - s )) ms"; return 0; fi
    sleep 0.5
  done
  echo "  \"$1\" not seen in $2 s"; return 1
}
play() {
  $A shell am force-stop $P; $A logcat -c
  echo "{\"t\": $(date +%s.%3N), \"what\": \"play\", \"n\": $1}" >> "$SLOG"
  # (the emulator's own clock, which the app's log lines carry)
  $A shell date +%s.%N > "$OUT/scrub-maker-start$1.txt"; PLAYED=$(date +%s%3N)
  $A shell am start -n $P/dev.icaruslab.marquee.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/$2\",\"title\":\"Scrub test\",\"plain\":true,\"accent\":\"#FF8A3D\"$3}'" >/dev/null
}
key() { $A shell input keyevent "$@"; }

echo "play 1: MKV, no Marquee server"
play 1 film.mkv ""
# (the app without the maker never logs: no point waiting the full minute for it)
if ! until_log "ScrubMaker" 12; then
  # an app without the maker (the "before" build): nothing here can pass, and waiting would only spend the clock
  for c in A1 A2 A3 A4 A5 A6 A7 D1 D2; do echo "FAIL $c: this build has no scrub maker (no ScrubMaker log line 12 s into the first play)"; done | tee "$OUT/scrub-maker-result.txt"
  echo "test took $(( $(date +%s) - T0 )) s in all"
  exit 1
fi
if until_log "ScrubMaker: pictures [1-9]" 60; then
  # the first pictures (one a minute) are in, the rest are being made: move the film with the timeline, then OK
  # (the controls hide 6 s after the start; Right then brings up the timeline and moves it)
  left=$(( 6500 - ($(date +%s%3N) - PLAYED) )); [ $left -gt 0 ] && sleep "$(( left / 1000 )).$(printf %03d $(( left % 1000 )))"
  key 22; sleep 0.4; key 22; sleep 0.3; key 22; sleep 0.2
  $A exec-out screencap -p > "$OUT/scrub-maker-mkv.png"
  key 23
  until_log "ScrubMaker: pictures [0-9]+/[0-9]+ final" 45
fi
lg > "$OUT/scrub-maker-play1.txt"

echo "play 2: MP4, a Marquee server with no pictures for it"
$A shell am start -n $P/dev.icaruslab.marquee.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
sleep 3
play 2 film.mp4 ',"scrubKey":"fn-made","scrubTitle":"Scrub test"'
until_log "ScrubMaker" 20 && until_log "ScrubMaker: upload" 60
lg > "$OUT/scrub-maker-play2.txt"

echo "play 3: MP4, the Marquee server has its pictures"
play 3 film.mp4 ',"scrubKey":"fn-seeded","scrubTitle":"Scrub test"'
until_log "ScrubMaker: reuse" 15
# paused, the controls hidden: Right then brings up the timeline and moves it, the card with its picture over it
sleep 1
key 127; sleep 0.5; key 4; sleep 0.8
key 22; sleep 0.4; key 22; sleep 0.4; key 22; sleep 0.3
$A exec-out screencap -p > "$OUT/scrub-maker-card.png"
lg > "$OUT/scrub-maker-play3.txt"

echo "play 4: an MKV the maker cannot do, the Marquee server has no pictures for it"
play 4 other.mkv ',"scrubKey":"fn-other","scrubTitle":"Other codec"'
until_log "ScrubMaker: (cannot|failed)" 15
sleep 1
# is it playing: the app's sound track is started (dumpsys audio), and the first Right lands off a whole second
$A shell dumpsys audio | grep -c 'state:started' > "$OUT/scrub-maker-play4-state.txt"
key 22; sleep 0.4; key 22; sleep 0.4
$A exec-out screencap -p > "$OUT/scrub-maker-nopicture.png"
lg > "$OUT/scrub-maker-play4.txt"
echo "{\"t\": $(date +%s.%3N), \"what\": \"end\"}" >> "$SLOG"
echo "plays took $(( $(date +%s) - T1 )) s (films $(( T1 - T0 )) s)"

python3 - "$OUT" <<'PY' | tee "$OUT/scrub-maker-result.txt"
import json, re, sys
out = sys.argv[1]
LINE = re.compile(r'^\s*(\d+\.\d+)\s+\d+\s+\d+\s+(\w)\s+(\w+)\s*:\s?(.*)$')
def app(n):
    rows = []
    for l in open('%s/scrub-maker-play%d.txt' % (out, n), errors='replace'):
        m = LINE.match(l.rstrip('\n'))
        if m: rows.append((float(m.group(1)), m.group(3), m.group(4)))
    return rows
server = [json.loads(l) for l in open(out + '/scrub-maker-server.log') if l.strip()]
def start(n): return float(open('%s/scrub-maker-start%d.txt' % (out, n)).read().strip())
def most_open(rows):
    # the most connections open at once for 150 ms or longer (the stand-in sees a close a moment after it happens)
    opened, spans = {}, []
    for e in rows:
        if e['what'] == 'open': opened[e['conn']] = e['t']
        if e['what'] == 'close' and e['conn'] in opened: spans.append((opened.pop(e['conn']), e['t']))
    spans += [(t, float('inf')) for t in opened.values()]
    best = 0
    for a, _ in spans:
        for n in range(len(spans), best, -1):
            ends = sorted((z for x, z in spans if x <= a < z), reverse=True)
            if len(ends) >= n and ends[n - 1] - a >= 0.15: best = n; break
    return best
def during(n):
    rows, on = [], False
    for e in server:
        if e['what'] in ('play', 'end'): on = e.get('n') == n; continue
        if on: rows.append(e)
    return rows
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
PICS = re.compile(r'pictures (\d+)/(\d+)( final)?, scrub read (\d+) bytes in (\d+) opens, keyframes (\d+) bytes, index (\d+) bytes')
def pictures(rows): return [(t, PICS.match(x)) for t, tag, x in rows if tag == 'ScrubMaker' and PICS.match(x)]
p1, p2, p3, p4 = app(1), app(2), app(3), app(4)
for n, rows in ((1, p1), (2, p2), (3, p3), (4, p4)):
    crash = [x for t, tag, x in rows if tag == 'AndroidRuntime']
    if crash: print('play %d crash: %s' % (n, ' | '.join(crash[:6])))
    said = [x for t, tag, x in rows if tag == 'ScrubMaker' and not x.startswith('read ')]
    print('play %d, the maker said: %s' % (n, ' | '.join(said[:40]) or 'nothing'))

# A1: pictures within 60 s of the play starting, both films; the card showed one
def first_pictures(n, rows):
    got = pictures(rows)
    return (got[0][0] - start(n), int(got[0][1].group(1)), int(got[0][1].group(2))) if got else None
a, b = first_pictures(1, p1), first_pictures(2, p2)
card = sum(1 for t, tag, x in p1 if tag == 'MarqueeScrub' and x.startswith('picture at'))
check('A1', bool(a and b and a[0] <= 60 and b[0] <= 60 and a[1] > 0 and b[1] > 0 and card > 0),
      'first pictures: MKV %s, MP4 %s; the card showed a picture %d times in play 1' % (
          '%d/%d after %.1f s' % (a[1], a[2], a[0]) if a else 'none', '%d/%d after %.1f s' % (b[1], b[2], b[0]) if b else 'none', card))

# A2: connections open at the source at once, while pictures were made (plays 1 and 2)
most = max(most_open(during(1)), most_open(during(2)))
made = bool(pictures(p1)) and bool(pictures(p2))
check('A2', made and most <= 2, 'most connections open at once: %d%s' % (most, '' if made else ' (no pictures were made)'))

# A3: play 1, after the first pictures: the hold when the timeline moved, the cut, no read until free
ok3, text3 = False, 'no hold after the first pictures'
got = pictures(p1)
if got:
    after = [(t, x) for t, tag, x in p1 if tag == 'ScrubMaker' and t >= got[0][0]]
    held = next(((t, x) for t, x in after if x.startswith('held:')), None)
    if held:
        free = next(((t, x) for t, x in after if x.startswith('free:') and t > held[0]), None)
        end = free[0] if free else float('inf')
        cuts = [int(re.match(r'cut (\d+) ms', x).group(1)) for t, x in after if held[0] <= t <= end and x.startswith('cut ')]
        reads = [x for t, x in after if x.startswith('read ') and held[0] + 0.05 < t < end]
        m = re.match(r'free: buffer (\d+) ms of (\d+)', free[1]) if free else None
        ok3 = bool(cuts) and max(cuts) <= 200 and not reads and bool(m) and int(m.group(1)) >= int(m.group(2)) - 1000
        text3 = '"%s"; cut after %s ms; %d scrub reads started before "%s"' % (held[1], cuts or 'no read in flight', len(reads), free[1] if free else 'never freed')
check('A3', ok3, text3)

# A4: the final count of each film
def final(rows):
    f = [m for t, m in pictures(rows) if m.group(3)]
    return f[-1] if f else None
f1, f2 = final(p1), final(p2)
def ratio(m): return int(m.group(4)) / max(1, int(m.group(6)))
check('A4', bool(f1 and f2 and ratio(f1) <= 2 and ratio(f2) <= 2), '; '.join(
    '%s: read %s bytes in %s opens for %s bytes of keyframes (%.2fx), index %s, %s/%s pictures' % (
        name, m.group(4), m.group(5), m.group(6), ratio(m), m.group(7), m.group(1), m.group(2)) if m else name + ': no final set'
    for name, m in (('MKV', f1), ('MP4', f2))))

# A5: play 3 used the server's pictures and read nothing
reuse = next((x for t, tag, x in p3 if tag == 'ScrubMaker' and x.startswith('reuse:')), None)
reads3 = sum(1 for t, tag, x in p3 if tag == 'ScrubMaker' and x.startswith('read '))
asked = [e for e in during(3) if e['what'] == 'server' and e['method'] == 'GET' and e['path'] == '/scrub/fn-seeded.bif']
most3 = most_open(during(3))
check('A5', bool(reuse and 'scrub read 0 bytes in 0 opens' in reuse and reads3 == 0 and asked and not asked[0]['has_url'] and most3 <= 1),
      '%s; %d scrub reads; the server was asked %d times; most source connections at once: %d' % (reuse or 'no reuse', reads3, len(asked), most3))

# A6: one PUT, a BIF, with the count the app logged
puts = [e for e in server if e['what'] == 'server' and e['method'] == 'PUT']
up = next((re.match(r'upload: (\d+), (\d+) pictures', x) for t, tag, x in p2 if tag == 'ScrubMaker' and x.startswith('upload:')), None)
check('A6', len(puts) == 1 and puts[0]['path'] == '/scrub/fn-made.bif' and puts[0]['magic'] and bool(up) and up.group(1) == '200' and int(up.group(2)) == puts[0]['count'],
      '%d PUT%s; the app logged %s' % (len(puts), (' of %d bytes to %s, BIF %s, %d pictures' % (puts[0]['bytes'], puts[0]['path'], puts[0]['magic'], puts[0]['count'])) if puts else '',
                                        'upload %s, %s pictures' % (up.group(1), up.group(2)) if up else 'no upload'))

# A7: the card was up with a picture for the screenshot; the comparison with the before run is the reviewer's
card3 = sum(1 for t, tag, x in p3 if tag == 'MarqueeScrub' and x.startswith('picture at'))
check('A7', card3 > 0, 'scrub-maker-card.png taken with the card showing a picture (%d shown); compare it with the before run' % card3)

# D1: every request the Marquee server got, all plays
# only the scrub routes count: the app's other calls to the server (/events, /server.json) are not about pictures
reqs = [e for e in server if e['what'] == 'server' and e['path'].startswith('/scrub/')]
gets = [e for e in reqs if e['method'] == 'GET']
bad = [e for e in reqs if e['method'] not in ('GET', 'PUT') or (e['method'] == 'GET' and (e['has_url'] or not e.get('make0')))]
check('D1', bool(gets) and not bad, '/scrub/ routes: %d GET (all with make=0, none with the film address: %s), %d PUT, %d DELETE, %d other' % (
    len(gets), 'yes' if not [e for e in gets if e['has_url'] or not e.get('make0')] else 'NO',
    sum(1 for e in reqs if e['method'] == 'PUT'), sum(1 for e in reqs if e['method'] == 'DELETE'),
    sum(1 for e in reqs if e['method'] not in ('GET', 'PUT', 'DELETE'))))

# D2: play 4, the film the maker cannot do
cannot = next((x for t, tag, x in p4 if tag == 'ScrubMaker' and (x.startswith('cannot:') or x.startswith('failed:'))), None)
heads = sum(1 for t, tag, x in p4 if tag == 'MarqueeScrub' and x.startswith('head'))
shown = sum(1 for t, tag, x in p4 if tag == 'MarqueeScrub' and x.startswith('picture at'))
crash4 = [x for t, tag, x in p4 if tag == 'AndroidRuntime']
state = open(out + '/scrub-maker-play4-state.txt').read().strip()
head1 = next((int(x.split()[1]) for t, tag, x in p4 if tag == 'MarqueeScrub' and x.startswith('head')), 0)
# a film stuck at its start puts the first Right on a whole step; a playing one lands wherever it had got to
playing = (state.isdigit() and int(state) > 0) or head1 % 1000 != 0
r4 = [e for e in during(4) if e['what'] == 'server' and e['path'].startswith('/scrub/')]
only = len(r4) == 1 and r4[0]['method'] == 'GET' and r4[0].get('make0') and not r4[0]['has_url'] and not r4[0]['found']
check('D2', bool(cannot) and playing and heads > 0 and shown == 0 and not crash4 and only,
      'the maker said "%s"; playing: %s; the card came up %d times with %d pictures; the server got %s' % (
          cannot or 'nothing', 'yes (%s sound tracks started, first Right from %d ms)' % (state or '?', head1) if playing else 'no (%s sound tracks started, first Right to %d ms)' % (state or '?', head1), heads, shown,
          ', '.join('%s %s%s' % (e['method'], e['path'], ' make=0' if e.get('make0') else '') for e in r4) or 'nothing'))
sys.exit(1 if fail else 0)
PY
rc=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $rc
