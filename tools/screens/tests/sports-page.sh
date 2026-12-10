#!/usr/bin/env bash
# Sports replay page (criteria: project file sports-detail/criteria.md), R1-R4, under 2 minutes, stand-ins only:
# tools/screens/sports-live-standin.py with DETAIL=1 is a Stremio API with SerioussportSync (UFC, F1), Nuvio Live Sports
# and a Cinemeta-like add-on with one film (tt0111161); tools/screens/downloads-standin.py (KINDS=movie) is the Marquee server
# with a download extension that takes films only. SSS's meta answers the
# Abu Dhabi Grand Prix (f1:AbuDhabiGrandPrix) as the real add-on does: type movie, a 1280x720 background (made here:
# grey with a red, green, blue and yellow 160 px square in its four corners), a blank logo, genres ["Formula 1"],
# country, releaseInfo 2025-12-07, no imdb_id. The page is opened by remote: Sports > RERUNS > F1 > Abu Dhabi Grand Prix.
#  R1 the replay page's icon row has no Download, Cancel download or Replace your copy (uiautomator content-desc),
#     with a server whose extension takes no events (the film page in R4 shows Download from the same server)
#  R2 the header picture's ImageView is 16:9 (bounds, within 2 px) and the whole image shows: in the screenshot's
#     crop of it, the four corner squares are there and square (a cropped picture cuts their height), each about
#     160/1280 of the width
#  R3 "Abu Dhabi Grand Prix" is text under the picture; the meta line under it reads "Sun, Dec 7, 2025 · Formula 1 ·
#     United Arab Emirates"; the icons are only Play / From the start / My List / Watched; no Thumbs, Trailer, More like
#     this or cast row
#  R4 a film page (tt0111161) shows Download, Thumbs up/down and More like this, and its banner (picture, logo) as on
#     main: with MAIN_APK set, the same page on that build is screenshotted and the banner crops compared
# Raw dumps, screenshots and crops go to $OUT. Prints PASS/FAIL per check.
set -u
OUT=${OUT:-sports-page}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
MAIN_APK=${MAIN_APK:-}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18520}; SERVER=${SERVER:-18521}
ffmpeg -loglevel error -y -f lavfi -i "color=c=gray:s=1280x720" -vf "drawbox=x=0:y=0:w=160:h=160:c=red:t=fill,drawbox=x=1120:y=0:w=160:h=160:c=lime:t=fill,drawbox=x=0:y=560:w=160:h=160:c=blue:t=fill,drawbox=x=1120:y=560:w=160:h=160:c=yellow:t=fill" -frames:v 1 "$WORK/event.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=black@0.0:s=400x150,format=rgba" -frames:v 1 "$WORK/blank.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=teal:s=1280x720" -frames:v 1 "$WORK/film.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=white:s=480x120" -frames:v 1 "$WORK/film-logo.png"
DETAIL=1 python3 -I tools/screens/sports-live-standin.py $PORT "$WORK/standin.log" "$WORK" & PS=$!
KINDS=movie python3 -I tools/screens/downloads-standin.py $SERVER "$WORK/server.log" & PD=$!
trap 'kill $PS $PD 2>/dev/null' EXIT
B=http://10.0.2.2:$PORT; S=http://10.0.2.2:$SERVER
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeSports:D 2>/dev/null; }
panel() { log | grep -F "panel: " | tail -1 | sed 's#.*panel: ##'; }
waitpanel() { local p="" u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do p=$(panel); case "$p" in *"$1"*) break;; esac; sleep 0.3; done; echo "$p"; }
key() { $A shell input keyevent "$1"; sleep 0.35; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
focused() { dump; python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    if 'focused="true"' in n:
        d = re.search(r'content-desc="([^"]*)"', n)
        if d and d.group(1): print(d.group(1)); break
PY
}
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1; }
# waits up to $2 s for a node whose text or content-desc is $1
waitnode() { local u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do dump; grep -qF "=\"$1\"" "$WORK/u.xml" && return 0; sleep 0.4; done; return 1; }
# the title page's left column (x 150-1100): its nodes as "class|text|desc|x1,y1,x2,y2", top to bottom
nodes() { python3 -I - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds", "[0,0][0,0]")))
    if x1 < 150 or x2 > 1100 or x2 - x1 <= 0: continue
    print("%s|%s|%s|%d,%d,%d,%d" % (n.get("class", "").split(".")[-1], n.get("text", ""), n.get("content-desc", ""), x1, y1, x2, y2))
PY
}
# the round icons (ImageViews with a content-desc) on the left column, in order
icons() { nodes "$1" | awk -F'|' '$1 == "ImageView" && $3 != "" { print $3 }' | paste -sd, -; }
# the page's top picture: the widest ImageView on the left column, as x1,y1,x2,y2
picture() { nodes "$1" | awk -F'|' '$1 == "ImageView" && $3 == "" { split($4, b, ","); w = b[3] - b[1]; if (w > best) { best = w; out = $4 } } END { print out }'; }

$A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null

# --- Sports > RERUNS > F1 > Abu Dhabi Grand Prix, by remote
$A logcat -c; $A shell am start -n $HOME_ACT --es testStremio $B/api --es testServer $S --es page sports >/dev/null
p=$(waitpanel "> RERUNS=4 @" 25)
# Down from the first LIVE sport to RERUNS (LIVE: 2 sports, then UPCOMING), OK, Down to F1
for _ in 1 2 3; do key 20; done
key 23
p=$(waitpanel "v RERUNS=4 | UFC=2 | F1=2 @ UFC" 5)
key 20
p=$(waitpanel "F1=2 @ F1 focus=true" 5)
key 22
on=""; n=0; while [ $n -lt 10 ]; do on=$(focused); [ "$on" = "Abu Dhabi Grand Prix" ] && break; [ "$on" = "Qatar Grand Prix" ] && key 20; sleep 0.3; n=$((n + 1)); done
echo "path: panel='$p' card='$on'" | tee -a "$OUT/result.txt"
key 23
n=0; while [ $n -lt 20 ]; do [ "$(front)" = TitleActivity ] && break; sleep 0.3; n=$((n + 1)); done
# settled: the name is in, the picture has been fetched and SSS has been asked for sources (Download is decided after)
waitnode "Abu Dhabi Grand Prix" 10
n=0; while [ $n -lt 20 ]; do grep -q 'GET /media/event.png' "$WORK/standin.log" && grep -q 'GET /sss/stream/movie/f1:AbuDhabiGrandPrix' "$WORK/standin.log" && break; sleep 0.3; n=$((n + 1)); done
sleep 3
dump replay
nodes "$OUT/replay.xml" > "$OUT/replay-nodes.txt"
ricons=$(icons "$OUT/replay.xml")

# --- R1: no Download, Cancel download or Replace your copy anywhere on the page
bad=$(grep -o -E 'content-desc="(Download|Cancel download|Replace your copy)"' "$OUT/replay.xml" | paste -sd, -)
asked=$(grep -c 'GET /downloads/extensions' "$WORK/server.log")
res R1 $([ "$(front)" = TitleActivity ] && [ -z "$bad" ] && [ -n "$ricons" ] && echo 1 || echo 0) "icons='$ricons' download-type icons='$bad' extension list asked=$asked"

# --- R2: the picture's box is 16:9 and the whole image shows (corner squares present and square)
box=$(picture "$OUT/replay.xml")
r2=$(python3 -I - "$OUT/replay.png" "$box" "$OUT/replay-header.png" <<'PY'
import sys
from PIL import Image
x1, y1, x2, y2 = map(int, sys.argv[2].split(","))
w, h = x2 - x1, y2 - y1
crop = Image.open(sys.argv[1]).convert("RGB").crop((x1, y1, x2, y2)); crop.save(sys.argv[3])
want = {"red": (255, 0, 0), "green": (0, 255, 0), "blue": (0, 0, 255), "yellow": (255, 255, 0)}
near = lambda p, c: all(abs(a - b) < 60 for a, b in zip(p, c))
side = round(w * 160 / 1280)
out, ok = [], abs(h * 16 - w * 9) <= 2 * 16
for name, (cx, cy) in {"red": (0, 0), "green": (1, 0), "blue": (0, 1), "yellow": (1, 1)}.items():
    # the square's middle line, across and down, from its corner of the box
    mx = side // 2 if cx == 0 else w - 1 - side // 2
    my = side // 2 if cy == 0 else h - 1 - side // 2
    across = sum(near(crop.getpixel((x, my)), want[name]) for x in range(w))
    down = sum(near(crop.getpixel((mx, y)), want[name]) for y in range(h))
    good = abs(across - side) <= 4 and abs(down - side) <= 4
    ok = ok and good
    out.append("%s %dx%d" % (name, across, down))
print("%d box=%dx%d (16:9 height %.1f) squares want %d: %s" % (ok, w, h, w * 9 / 16, side, ", ".join(out)))
PY
)
res R2 "${r2%% *}" "bounds=[$box] ${r2#* } crop=$OUT/replay-header.png"

# --- R3: the name under the picture, the meta line, the icons, nothing film-only
r3=$(python3 -I - "$OUT/replay-nodes.txt" "$box" "$ricons" <<'PY'
import sys
rows = [l.rstrip("\n").split("|") for l in open(sys.argv[1], encoding="utf-8")]
pb = int(sys.argv[2].split(",")[3]) if sys.argv[2] else 0
icons = [i for i in sys.argv[3].split(",") if i]
name = [r for r in rows if r[0] == "TextView" and r[1] == "Abu Dhabi Grand Prix"]
ny = list(map(int, name[0][3].split(","))) if name else [0, 0, 0, 0]
under = bool(name) and ny[1] >= pb
# the meta line: the texts on the first line below the name
below = sorted((list(map(int, r[3].split(","))), r[1]) for r in rows if r[0] == "TextView" and r[1] and int(r[3].split(",")[1]) >= ny[3])
line = []
if below:
    top = below[0][0][1]
    line = [t for b, t in sorted(below, key=lambda e: e[0][0]) if abs(b[1] - top) <= 6]
meta = " · ".join(line)
allowed = {"Play", "From the start", "My List", "Watched", "Mark as watched", "Mark as unwatched"}
film_only = [i for i in icons if i in {"Thumbs up", "Thumbs down", "Trailer", "More like this"}]
cast = [r for r in rows if r[0] == "HorizontalScrollView"]
ok = (under and meta == "Sun, Dec 7, 2025 · Formula 1 · United Arab Emirates" and set(icons) <= allowed
      and {"Play", "My List"} <= set(icons) and any("atched" in i for i in icons) and not film_only and not cast)
print("%d name='%s' at y=%d (picture ends %d) meta='%s' icons='%s' film-only='%s' cast rows=%d"
      % (ok, name[0][1] if name else "", ny[1], pb, meta, ",".join(icons), ",".join(film_only), len(cast)))
PY
)
res R3 "${r3%% *}" "${r3#* }"

# --- R4: a film's page, as on main (Download from the same server, thumbs, More like this, its banner)
film() {
    $A shell am force-stop $PKG; $A logcat -c
    $A shell am start -n $HOME_ACT --es testStremio $B/api --es testServer $S >/dev/null; sleep 3
    $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'The Shawshank Redemption'" >/dev/null
    waitnode "Download" 12
    sleep 1.5
    dump "$1"
}
film film
ficons=$(icons "$OUT/film.xml")
fbox=$(picture "$OUT/film.xml")
same="no main build given"; banner_ok=1
if [ -n "$MAIN_APK" ]; then
    $A install -r "$MAIN_APK" >/dev/null
    film film-main
    $A install -r "$APK" >/dev/null
    mbox=$(picture "$OUT/film-main.xml")
    same=$(python3 -I - "$OUT/film.png" "$OUT/film-main.png" "$fbox" "$mbox" "$OUT" <<'PY'
import sys
from PIL import Image, ImageChops, ImageStat
a, b = Image.open(sys.argv[1]).convert("RGB"), Image.open(sys.argv[2]).convert("RGB")
fb, mb = sys.argv[3], sys.argv[4]
box = tuple(map(int, fb.split(",")))
ca, cb = a.crop(box), b.crop(box)
ca.save(sys.argv[5] + "/film-header.png"); cb.save(sys.argv[5] + "/film-main-header.png")
diff = max(ImageStat.Stat(ImageChops.difference(ca, cb)).mean)
print("%d banner box branch=[%s] main=[%s] mean pixel difference=%.2f" % (fb == mb and diff < 2, fb, mb, diff))
PY
)
    banner_ok=${same%% *}; same=${same#* }
    micons=$(icons "$OUT/film-main.xml"); same="$same main icons='$micons'"
fi
has() { echo ",$ficons," | grep -qF ",$1,"; }
res R4 $(has Download && has "Thumbs up" && has "Thumbs down" && has "More like this" && [ "$banner_ok" = 1 ] && echo 1 || echo 0) "icons='$ficons' $same"

$A logcat -d > "$OUT/logcat.txt" 2>/dev/null
cp "$WORK/standin.log" "$OUT/standin.log"; cp "$WORK/server.log" "$OUT/server.log"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
