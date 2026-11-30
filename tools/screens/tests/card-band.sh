#!/usr/bin/env bash
# Continue watching card: no dark band under its text (Bikram, 2026-11-30). Under 2 minutes.
#  C1 a pixel patch in the card's bottom band, below its text, matches the card's own backdrop picture
#     (the same picture fetched on the runner, centre-cropped to the card) within 10 per channel
#  C2 is read from the before/after screenshots this run saves (card-band.png in each build's artifact)
# Prints PASS/FAIL.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }
# the second Continue watching card (not focused, so not grown): The Shawshank Redemption
TT=tt0111161; NAME="The Shawshank Redemption"
curl -sL "https://images.metahub.space/background/medium/$TT/img" -o "$WORK/backdrop.jpg"

$A shell pm clear $PKG >/dev/null
$A shell am start -n $HOME_ACT --ez testLibrary true >/dev/null; sleep 3
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT >/dev/null; sleep 12
$A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml > "$WORK/u.xml"
cp "$WORK/u.xml" "$OUT/card-band.xml"
$A exec-out screencap -p > "$OUT/card-band.png"

python3 - "$WORK/u.xml" "$NAME" "$OUT/card-band.png" "$WORK/backdrop.jpg" <<'PY' | tee "$WORK/c1.txt"
import re, sys, subprocess
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
card = None
for m in re.finditer(r'<node [^>]*>', x):
    n = m.group(0)
    if 'content-desc="%s"' % sys.argv[2] in n and 'FrameLayout' in n:
        card = tuple(map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())); break
if not card: print("FAIL no card"); sys.exit()
l, t, r, b = card; w, h = r - l, b - t
def rgb(path, vf):
    raw = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", path, "-vf", vf, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], capture_output=True).stdout
    px = [raw[i:i + 3] for i in range(0, len(raw), 3)]
    return tuple(sum(p[c] for p in px) / max(len(px), 1) for c in range(3))
# the patch: 8x8 px, 20-28 px in from the right edge, 10-18 px up from the bottom (below the text, above the progress track)
px, py = w - 28, h - 18
shot = rgb(sys.argv[3], "crop=8:8:%d:%d" % (l + px, t + py))
back = rgb(sys.argv[4], "scale=%d:%d:force_original_aspect_ratio=increase,crop=%d:%d,crop=8:8:%d:%d" % (w, h, w, h, px, py))
d = max(abs(a - c) for a, c in zip(shot, back))
print("%s card %s; screen %s, backdrop %s, max diff %.0f" % ("PASS" if d <= 10 else "FAIL", card, tuple(round(v) for v in shot), tuple(round(v) for v in back), d))
PY
grep -q '^PASS' "$WORK/c1.txt" && ok=1 || ok=0
res C1 $ok "$(cat "$WORK/c1.txt")"

echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
