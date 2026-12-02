#!/usr/bin/env bash
# Scrub picture colours (ScrubMaker's shaders). Three plays of a 30 s film (640x360 HEVC MKV, a keyframe every 2 s)
# with no colour element in the MKV, so only the stream itself says what it is:
#   K1 PQ (HDR10): the log says transfer 6 from the decoder and the pq shader; the picture at 20 s is within dE 10
#      of the same frame toned by ffmpeg (zscale to linear light, 100 nits = 1, BT.709, tonemap=mobius:desat=0:peak=10)
#   K2 SDR: the plain shader; the picture at 20 s is within dE 3 of the source frame
#   K3 HLG: the log says transfer 7 and the hlg shader; the picture is within dE 10 of the same frame toned by ffmpeg
# dE is CIE76 between the pictures' mean colours. The pictures come from the set the app sends the stand-in server.
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
mkdir -p "$WORK/films" "$WORK/bifs" "$WORK/puts" "$WORK/ref" "$OUT"
T0=$(date +%s)
SRC="testsrc2=size=640x360:rate=10:duration=30"
X265="-c:v libx265 -preset ultrafast -qp 18 -pix_fmt yuv420p"
# SDR: BT.709. PQ and HLG: the same picture with 1.0 at 100 nits, in BT.2020; the colour is said only in the stream
ffmpeg -loglevel error -f lavfi -i "$SRC" $X265 -x265-params "keyint=20:min-keyint=20:log-level=error:colorprim=bt709:transfer=bt709:colormatrix=bt709" "$WORK/films/sdr.mkv" </dev/null &
ffmpeg -loglevel error -f lavfi -i "$SRC" -vf "zscale=tin=bt709:min=bt709:pin=bt709:rin=tv:t=smpte2084:m=bt2020nc:p=bt2020:r=tv:npl=100,format=yuv420p" $X265 \
  -x265-params "keyint=20:min-keyint=20:log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc" "$WORK/films/pq.mkv" </dev/null &
ffmpeg -loglevel error -f lavfi -i "$SRC" -vf "zscale=tin=bt709:min=bt709:pin=bt709:rin=tv:t=arib-std-b67:m=bt2020nc:p=bt2020:r=tv:npl=100,format=yuv420p" $X265 \
  -x265-params "keyint=20:min-keyint=20:log-level=error:colorprim=bt2020:transfer=arib-std-b67:colormatrix=bt2020nc" "$WORK/films/hlg.mkv" </dev/null &
wait
# ffmpeg also writes the colour into the MKV's Colour element: turn it into a Void element of the same size, so only
# the HEVC stream (its VUI) says what the colour is
for f in sdr pq hlg; do
  [ -s "$WORK/films/$f.mkv" ] || { echo "film $f.mkv was not made"; continue; }
  python3 - "$WORK/films/$f.mkv" <<'STRIP'
import sys
p = sys.argv[1]; b = bytearray(open(p, 'rb').read())
i = b.find(b'\x55\xb0', 0, 8192)
if i >= 0 and b[i + 2] & 0x80:
    n = b[i + 2] & 0x7f
    b[i:i + 3] = bytes([0xEC, 0x40 | (n >> 8), n & 0xff])
    open(p, 'wb').write(b)
print('%s: Colour element %s' % (p.rsplit('/', 1)[-1], 'made void' if i >= 0 else 'not there'))
STRIP
done
# the references: the frame at 20 s, 320 wide, as the app's pictures
ffmpeg -loglevel error -ss 20 -i "$WORK/films/sdr.mkv" -frames:v 1 -vf "scale=320:-2" -pix_fmt rgb24 -f rawvideo "$WORK/ref/sdr.rgb" </dev/null
for f in pq:smpte2084 hlg:arib-std-b67; do
  ffmpeg -loglevel error -ss 20 -i "$WORK/films/${f%%:*}.mkv" -frames:v 1 -vf "zscale=tin=${f#*:}:min=bt2020nc:pin=bt2020:rin=tv:t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=mobius:param=0.3:desat=0:peak=10,zscale=t=iec61966-2-1:m=bt709:r=pc,format=rgb24,scale=320:-2" \
    -pix_fmt rgb24 -f rawvideo "$WORK/ref/${f%%:*}.rgb" </dev/null
done
ls -l "$WORK/ref"
SLOG="$OUT/scrub-colour-server.log"; : > "$SLOG"
SAVE_PUTS="$WORK/puts" python3 "$HERE/scrub-maker.py" "$WORK/films" "$WORK/bifs" "$SLOG" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
echo "films ready in $(( $(date +%s) - T0 )) s"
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
$A shell pm clear $P >/dev/null
$A shell am start -n $P/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testServer http://10.0.2.2:8097 >/dev/null
sleep 2
for f in sdr pq hlg; do
  T1=$(date +%s)
  $A shell am force-stop $P; $A logcat -c
  $A shell am start -n $P/com.notdxbi.dxbi.tv.PlayerActivity \
    --es stream "'{\"url\":\"http://10.0.2.2:8096/$f.mkv\",\"title\":\"Colour test\",\"plain\":true,\"accent\":\"#FF8A3D\",\"scrubKey\":\"fn-colour-$f\",\"scrubTitle\":\"tt000000$f\"}'" >/dev/null
  until_log "ScrubMaker: (upload|cannot|failed)" 30
  lg > "$OUT/scrub-colour-$f.txt"
  echo "$f took $(( $(date +%s) - T1 )) s"
done
$A shell am force-stop $P

python3 - "$OUT" "$WORK" <<'PY' | tee "$OUT/scrub-colour-result.txt"
import os, re, subprocess, sys
out, work = sys.argv[1], sys.argv[2]
fail = False
def check(name, ok, text):
    global fail
    print(('PASS ' if ok else 'FAIL ') + name + ': ' + text)
    fail = fail or not ok
def mean(rgb):
    n = len(rgb) // 3
    return [sum(rgb[i::3]) / n / 255 for i in range(3)] if n else None
def lab(c):
    lin = [((v + 0.055) / 1.055) ** 2.4 if v > 0.04045 else v / 12.92 for v in c]
    x = (0.4124 * lin[0] + 0.3576 * lin[1] + 0.1805 * lin[2]) / 0.95047
    y = 0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2]
    z = (0.0193 * lin[0] + 0.1192 * lin[1] + 0.9505 * lin[2]) / 1.08883
    f = lambda t: t ** (1 / 3) if t > 0.008856 else 7.787 * t + 16 / 116
    return (116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
def picture(key, spot):
    """The JPEG of [spot] in the set the app sent, as raw RGB"""
    path = os.path.join(work, 'puts', key + '.bif')
    if not os.path.exists(path): return None
    b = open(path, 'rb').read()
    u = lambda at: int.from_bytes(b[at:at + 4], 'little')
    start, end = u(64 + spot * 8 + 4), u(64 + (spot + 1) * 8 + 4)
    return subprocess.run(['ffmpeg', '-loglevel', 'error', '-i', '-', '-pix_fmt', 'rgb24', '-f', 'rawvideo', '-'], input=b[start:end], capture_output=True).stdout
for name, f, shader, transfer, limit in (('K1', 'pq', 'pq', '6', 10), ('K2', 'sdr', 'plain', None, 3), ('K3', 'hlg', 'hlg', '7', 10)):
    log = open('%s/scrub-colour-%s.txt' % (out, f), errors='replace').read()
    col = re.findall(r'colour: transfer (\d+) from the (\w+), shader (\w+)', log)
    last = col[-1] if col else None
    crash = 'AndroidRuntime' in log
    pic = picture('fn-colour-' + f, 2)
    ref = open(os.path.join(work, 'ref', f + '.rgb'), 'rb').read() if os.path.exists(os.path.join(work, 'ref', f + '.rgb')) else b''
    mp, mr = mean(pic) if pic else None, mean(ref)
    de = sum((a - b) ** 2 for a, b in zip(lab(mp), lab(mr))) ** 0.5 if mp and mr else None
    shader_ok = bool(last and last[2] == shader and (transfer is None or (last[0] == transfer and last[1] == 'decoder')))
    check(name, shader_ok and de is not None and de <= limit and not crash,
          'colour lines %s; picture mean %s, reference %s, dE %s (limit %d)%s' % (
              col or 'none', ['%.3f' % v for v in mp] if mp else 'none', ['%.3f' % v for v in mr] if mr else 'none',
              '%.1f' % de if de is not None else '-', limit, '; crash' if crash else ''))
    if not col:
        print('  maker said: ' + ' | '.join(re.findall(r'ScrubMaker: (.*)', log))[:600])
sys.exit(1 if fail else 0)
PY
RC=${PIPESTATUS[0]}
echo "test took $(( $(date +%s) - T0 )) s in all"
exit $RC
