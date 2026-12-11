#!/usr/bin/env bash
# Continue watching cards, option B (Bikram, 2026-12-11). Seed: testLibrary (Breaking Bad S1 E2 newest, then Shawshank;
# both 10 of 50 min in, so 40 min left). One check per agreed criterion, read from uiautomator dumps and a screenshot:
#  C1 focused Breaking Bad card's first line is "S1 E2 · <episode name>"; at rest it is "Breaking Bad"
#  C2 focused card: orange progress-bar pixels inside the white focus ring
#  C3 every card's name and time line sit below its picture
#  C4 every time line is "N min left" / "Xh Ym left" (no "% watched"); Shawshank's title page has no "watched ·"
#  C5 the Movies page's Continue watching card has its words below the picture too
#  C6 the focused card is the same size as at rest
# Prints PASS/FAIL per criterion.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=${PKG:-dev.icaruslab.marquee}
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
mkdir -p "$OUT"; : > "$OUT/result.txt"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$OUT/$1.xml" >/dev/null 2>&1; }
T1=$(date +%s)
$A shell am force-stop $PKG
$A shell am start -W -n $HOME_ACT --ez testLibrary true >/dev/null; sleep 9
dump focused; $A exec-out screencap -p > "$OUT/focused.png"
$A shell input keyevent 22; sleep 2
dump rest
python3 - "$OUT" <<'PY' >> "$OUT/result.txt"
import re, sys, xml.etree.ElementTree as ET
out = sys.argv[1]
def nodes(f): return list(ET.parse(f"{out}/{f}.xml").iter("node"))
def b(n): x1,y1,x2,y2 = map(int, re.findall(r"\d+", n.get("bounds"))); return x1,y1,x2,y2
def card(ns, name): return next((n for n in ns if n.get("content-desc") == name), None)
F, R = nodes("focused"), nodes("rest")
texts = lambda ns: [n.get("text") for n in ns if n.get("text")]
bb = card(F, "Breaking Bad")
first = [t for t in texts(F) if re.match(r"^S1 E2 · (?!.*\bleft\b).+$", t)]
ok1 = bb is not None and bb.get("focused") == "true" and bool(first) and "Breaking Bad" in texts(R)
print(("PASS" if ok1 else "FAIL") + f" C1: focused line {first or texts(F)[:8]}; at rest has 'Breaking Bad' = {'Breaking Bad' in texts(R)}")
# C3: words under the picture
def under(ns, name):
    c = card(ns, name)
    if c is None: return False
    x1,y1,x2,y2 = b(c)
    lines = [n for n in ns if n.get("text") and x1-10 <= b(n)[0] <= x2 and b(n)[1] >= y2 - 1 and b(n)[1] < y2 + 200]
    return len(lines) >= 2
ok3 = under(R, "Breaking Bad") and under(R, "The Shawshank Redemption")
print(("PASS" if ok3 else "FAIL") + f" C3: lines below picture: Breaking Bad {under(R,'Breaking Bad')}, Shawshank {under(R,'The Shawshank Redemption')}")
# C4 (cards part)
times = [t for t in texts(F) + texts(R) if "left" in t or "watched" in t]
good = re.compile(r"^(S\d+ E\d+ · )?(\d+ min|\d+h( \d+m)?) left$")
bad = [t for t in times if not good.match(t)]
print(("PASS" if times and not bad else "FAIL") + f" C4a: time lines {sorted(set(times))}, off-pattern {bad}")
# C6: same size focused vs rest
s1 = b(bb); s2 = b(card(R, "Breaking Bad"))
w1, h1, w2, h2 = s1[2]-s1[0], s1[3]-s1[1], s2[2]-s2[0], s2[3]-s2[1]
print(("PASS" if (w1, h1) == (w2, h2) else "FAIL") + f" C6: focused {w1}x{h1}, at rest {w2}x{h2}")
open(f"{out}/card.txt","w").write(" ".join(map(str, s1)))
PY
# C2: orange pixels in the focused card's bottom strip, inside the 3 dp ring
python3 - "$OUT" <<'PY' >> "$OUT/result.txt"
import sys, struct, zlib
out = sys.argv[1]
x1,y1,x2,y2 = map(int, open(f"{out}/card.txt").read().split())
d = open(f"{out}/focused.png","rb").read()
w, h = struct.unpack(">II", d[16:24]); ct = d[25]; bpp = 4 if ct == 6 else 3
idat = b""; i = 8
while i < len(d):
    n = struct.unpack(">I", d[i:i+4])[0]; t = d[i+4:i+8]
    if t == b"IDAT": idat += d[i+8:i+8+n]
    i += 12 + n
raw = zlib.decompress(idat); stride = w*bpp; rows = []; prev = bytearray(stride); p = 0
for _ in range(h):
    f = raw[p]; line = bytearray(raw[p+1:p+1+stride]); p += 1 + stride
    for k in range(stride):
        a = line[k-bpp] if k >= bpp else 0; up = prev[k]; c = prev[k-bpp] if k >= bpp else 0
        if f == 1: line[k] = (line[k] + a) & 255
        elif f == 2: line[k] = (line[k] + up) & 255
        elif f == 3: line[k] = (line[k] + (a + up)//2) & 255
        elif f == 4:
            pa, pb, pc = abs(up-c), abs(a-c), abs(a+up-2*c)
            line[k] = (line[k] + (a if pa <= pb and pa <= pc else up if pb <= pc else c)) & 255
    rows.append(line); prev = line
ring = max(3, (x2-x1)//60)  # 3 dp ring
orange = 0
for y in range(y2 - (y2-y1)//4, y2 - ring - 1):
    for x in range(x1 + ring + 2, x1 + (x2-x1)//6):
        r, g, bl = rows[y][x*bpp:x*bpp+3]
        if r > 220 and 110 < g < 170 and bl < 110: orange += 1
print(("PASS" if orange > 20 else "FAIL") + f" C2: {orange} orange pixels inside the ring, bottom strip of the focused card")
PY
tail -2 "$OUT/result.txt"
# C4b: Shawshank's title page (OK on it, focused now) has the same "… left" form, no "watched ·"
$A shell input keyevent 23; sleep 5; dump title
n=$(grep -o 'text="[^"]*watched · [^"]*"' "$OUT/title.xml" | wc -l); l=$(grep -oE 'text="[^"]*(min|m|h) left[^"]*"' "$OUT/title.xml" | head -3 | tr '\n' ' ')
if [ "$n" = 0 ] && [ -n "$l" ]; then res C4b 1 "title page: $l; 'watched ·' $n"; else res C4b 0 "title page: '$l'; 'watched ·' $n"; fi
# C5: Movies page
$A shell am force-stop $PKG
$A shell am start -W -n $HOME_ACT --ez testLibrary true --es page movies >/dev/null; sleep 9; dump movies
python3 - "$OUT" <<'PY' >> "$OUT/result.txt"
import re, sys, xml.etree.ElementTree as ET
out = sys.argv[1]; ns = list(ET.parse(f"{out}/movies.xml").iter("node"))
b = lambda n: list(map(int, re.findall(r"\d+", n.get("bounds"))))
c = next((n for n in ns if n.get("content-desc") == "The Shawshank Redemption"), None)
ok = False; got = []
if c is not None:
    x1,y1,x2,y2 = b(c)
    got = [n.get("text") for n in ns if n.get("text") and x1-10 <= b(n)[0] <= x2 and y2-1 <= b(n)[1] < y2+200]
    ok = len(got) >= 2
print(("PASS" if ok else "FAIL") + f" C5: Movies page Shawshank card, lines below picture {got}")
PY
tail -1 "$OUT/result.txt"
$A shell am force-stop $PKG
grep -q FAIL "$OUT/result.txt" && fail=1
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
exit $fail
