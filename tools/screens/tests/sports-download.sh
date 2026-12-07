#!/usr/bin/env bash
# Sports replay Download through sportlib (PR 339; Bikram, 2026-12-07: "sportlib on home-server"), stand-ins only, each
# check under 2 minutes:
#  - tools/screens/sports-live-standin.py, DETAIL=1: the Stremio API with SerioussportSync (its Abu Dhabi Grand Prix
#    replay, 2025-12-07, f1:AbuDhabiGrandPrix) and a Cinemeta-like film (tt0111161); also a Marquee server with movielib
#    on (/server.json), used for the film page as sports-page.sh's R4 does
#  - tools/screens/sportlib-standin.py: a stand-in sportlib (Formula 1; the Abu Dhabi race, its qualifying and the Qatar
#    race; a search answers 5 releases of the season, 3 of them the Abu Dhabi race)
#  - marquee-server built from this tree, sportlib_URL at the stand-in (key "test")
# The replay is opened by remote: Sports > RERUNS > F1 > Abu Dhabi Grand Prix. State from uiautomator dumps and the
# stand-ins' logs; raw dumps and screenshots go to $OUT. Prints PASS/FAIL per check.
#  S1 the replay page shows Download (content-desc) when the server has sportlib (/server.json features.sportlib)
#  S2 OK on Download lists that event's releases: the server found sportlib's event 169 by league+day+name, the panel
#     says "3 from your indexers", no card names Qatar or Qualifying, no error text; the server's own answer lists 3
#  S3 OK on the first release, then Download in the dialog: sportlib gets that one grab; the page shows "Downloading x%
#     · <client>"; Back and OK on the same card: the page shows it again (a higher %), no Download icon, Cancel download
#     shows, and sportlib still has 1 grab
#  S5 the Download panel's line says "Saves to Jellyfin · Sports" on the replay, "Saves to Jellyfin · Movies" on a film
#  S6 a film's page (tt0111161) as on main (sports-page.sh's R4): Download, Thumbs up/down, More like this; with MAIN_APK
#     set, the same page on main: same icons, same banner crop, and the film's Download panel line equal to main's
#     apart from S5's "Saves to" part
set -u
OUT=${OUT:-sports-download}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
MAIN_APK=${MAIN_APK:-}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18571}; sportlib=${sportlib:-18572}; SERVER=${SERVER:-18573}
ffmpeg -loglevel error -y -f lavfi -i "color=c=gray:s=1280x720" -frames:v 1 "$WORK/event.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=black@0.0:s=400x150,format=rgba" -frames:v 1 "$WORK/blank.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=teal:s=1280x720" -frames:v 1 "$WORK/film.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=white:s=480x120" -frames:v 1 "$WORK/film-logo.png"
DETAIL=1 python3 -I "$ROOT/tools/screens/sports-live-standin.py" $PORT "$WORK/standin.log" "$WORK" & P1=$!
python3 -I "$ROOT/tools/screens/sportlib-standin.py" $sportlib "$WORK/sportlib.log" & P2=$!
(cd "$ROOT/server" && go build -o "$WORK/ms" ./cmd/marquee-server) || { echo "FAIL setup: server build"; exit 1; }
mkdir -p "$WORK/data"
SERVER_DATA="$WORK/data" SERVER_LISTEN=127.0.0.1:$SERVER sportlib_URL=http://127.0.0.1:$sportlib sportlib_API_KEY=test SCRUB_ENABLED=false \
  "$WORK/ms" > "$WORK/ms.log" 2>&1 & P3=$!
trap 'kill $P1 $P2 $P3 2>/dev/null' EXIT
B=http://10.0.2.2:$PORT; S=http://10.0.2.2:$SERVER; LS=http://127.0.0.1:$SERVER
sleep 1
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeSports:D 2>/dev/null; }
panel() { log | grep -F "panel: " | tail -1 | sed 's#.*panel: ##'; }
waitpanel() { local p="" u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do p=$(panel); case "$p" in *"$1"*) break;; esac; sleep 0.3; done; echo "$p"; }
key() { $A shell input keyevent "$1"; sleep "${2:-0.35}"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
# every text and content-desc on screen, one a line
texts() { python3 -I -c 'import re,sys; x=open(sys.argv[1],encoding="utf-8",errors="ignore").read(); print("\n".join(t for t in re.findall(r"(?:text|content-desc)=\"([^\"]+)\"", x)))' "$WORK/u.xml"; }
# the focused node's text, else its content-desc
focused() { dump; python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    if 'focused="true"' in n:
        t = re.search(r' text="([^"]*)"', n); d = re.search(r'content-desc="([^"]*)"', n)
        v = (t.group(1) if t else "") or (d.group(1) if d else "")
        if v: print(v); break
PY
}
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1; }
# waits up to $2 s for a node whose text or content-desc matches $1 (grep -E, whole value)
waitnode() { local u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do dump; texts | grep -qxE "$1" && return 0; sleep 0.4; done; return 1; }
# the round icons (ImageViews with a content-desc) on the page's left column, in order
icons() { python3 -I - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
out = []
for n in ET.parse(sys.argv[1]).iter("node"):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds", "[0,0][0,0]")))
    if x1 >= 150 and x2 <= 1100 and x2 > x1 and n.get("class", "").endswith("ImageView") and n.get("content-desc"): out.append(n.get("content-desc"))
print(",".join(out))
PY
}
# Right along the icon row until $1 is focused, then OK
press_icon() { for _ in $(seq 1 9); do [ "$(focused)" = "$1" ] && { key 23; return 0; }; key 22; done; return 1; }
grabs() { curl -s 127.0.0.1:$sportlib/state | python3 -I -c 'import json,sys; print(len(json.load(sys.stdin)["grabs"]))'; }
# the page's progress line, if any
dl_line() { texts | grep -E 'Downloading [0-9]+%' | head -1; }
pct() { echo "$1" | sed -n 's/.*Downloading \([0-9]*\)%.*/\1/p'; }
open_replay() {
    for _ in 1 2 3; do key 20; done; key 23
    waitpanel "v RERUNS=4 | UFC=2 | F1=2 @ UFC" 5 >/dev/null
    key 20; waitpanel "F1=2 @ F1 focus=true" 5 >/dev/null
    key 22
    local on="" n=0; while [ $n -lt 10 ]; do on=$(focused); [ "$on" = "Abu Dhabi Grand Prix" ] && break; [ "$on" = "Qatar Grand Prix" ] && key 20; sleep 0.3; n=$((n + 1)); done
    echo "path: panel='$(panel)' card='$on'" >> "$OUT/result.txt"
    key 23
    n=0; while [ $n -lt 20 ]; do [ "$(front)" = TitleActivity ] && break; sleep 0.3; n=$((n + 1)); done
    waitnode "Abu Dhabi Grand Prix" 10
}

$A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null

# --- S1: the replay page, with sportlib on the server
t=$(date +%s)
sj=$(curl -s $LS/server.json)
$A logcat -c; $A shell am start -n $HOME_ACT --es testStremio $B/api --es testServer $S --es page sports >/dev/null
waitpanel "> RERUNS=4 @" 25 >/dev/null
open_replay
waitnode "Download" 15; dump s1-replay
ric=$(icons "$OUT/s1-replay.xml")
ev=$(grep -E '^GET /api/(leagues|events)' "$WORK/sportlib.log" | paste -sd, -)
res S1 $([ "$(front)" = TitleActivity ] && echo ",$ric," | grep -q ',Download,' && echo "$sj" | grep -q '"sportlib":true' && echo 1 || echo 0) \
  "icons='$ric'; server.json features: $(echo "$sj" | grep -o '"features":{[^}]*}'); sportlib asked: $ev ($(( $(date +%s) - t )) s)"

# --- S2 + S5 (replay): OK on Download
t=$(date +%s)
press_icon Download
waitnode '.*(from your indexers|has no releases for this event yet|failed).*' 30; sleep 1; dump s2-panel
line=$(texts | grep -F 'Saves to' | head -1)
cards=$(texts | grep -iE 'formula|abu|qatar|qualifying' | paste -sd'|' -)
bad=$(texts | grep -iE "qatar|qualifying|couldn't|error|failed" | paste -sd'|' -)
srch=$(grep -E '^POST /api/event/[0-9]+/search' "$WORK/sportlib.log" | paste -sd, -)
res S2 $(echo "$line" | grep -qF '3 from your indexers' && [ -z "$bad" ] && [ "$srch" = "POST /api/event/169/search" ] && echo 1 || echo 0) \
  "line='$line'; sportlib searched: $srch; release texts: '$cards'; Qatar/Qualifying/error texts: '${bad:-none}' ($(( $(date +%s) - t )) s)"
s5r="$line"

# --- S3: send the first (best) release; progress; leave and come back
t=$(date +%s)
first=$(focused)
key 23 1
waitnode 'Download this\?' 8; dump s3-dialog
dq=$(texts | grep -A3 -F 'Download this?' | paste -sd'|' -)
for _ in 1 2 3; do case "$(focused)" in [Dd][Oo][Ww][Nn][Ll][Oo][Aa][Dd]) break;; esac; key 22; done
key 23 1
u=$(( $(date +%s) + 30 )); a=""; while [ "$(date +%s)" -lt "$u" ]; do dump; a=$(dl_line); [ -n "$a" ] && break; sleep 1; done
dump s3-downloading; g1=$(grabs); gl=$(grep '^GRAB' "$WORK/sportlib.log" | paste -sd, -)
key 4 1.5
n=0; while [ $n -lt 15 ]; do [ "$(front)" = HomeActivity ] && break; sleep 0.3; n=$((n + 1)); done
back=$(focused)
key 23
n=0; while [ $n -lt 20 ]; do [ "$(front)" = TitleActivity ] && break; sleep 0.3; n=$((n + 1)); done
u=$(( $(date +%s) + 20 )); b=""; while [ "$(date +%s)" -lt "$u" ]; do dump; b=$(dl_line); [ -n "$b" ] && break; sleep 1; done
sleep 1; dump s3-reopened; b=$(dl_line); ic3=$(icons "$OUT/s3-reopened.xml"); g2=$(grabs)
res S3 $([ -n "$a" ] && [ -n "$b" ] && echo "$a" | grep -qE 'Downloading [0-9]+% .*· (SABnzbd|qBitswarm)$' && [ "$(pct "$b")" -gt "$(pct "$a")" ] \
  && ! echo ",$ic3," | grep -q ',Download,' && echo ",$ic3," | grep -q ',Cancel download,' && [ "$g1" = 1 ] && [ "$g2" = 1 ] && echo 1 || echo 0) \
  "picked '$first'; dialog '$dq'; sportlib: $gl; page: '$a'; back on '$back', reopened: '$b'; icons '$ic3'; grabs $g1 then $g2 ($(( $(date +%s) - t )) s)"

# the server's own answer for the event (after the grab: a search doesn't change the queue)
rel=$(curl -s -m60 "$LS/sportlib/releases?event=169" | python3 -I -c 'import json,sys; r=json.load(sys.stdin)["releases"]; print("%d: %s" % (len(r), " | ".join("%s %s" % (x["title"], x.get("sizeLabel","")) for x in r)))')
echo "server /sportlib/releases?event=169 -> $rel" | tee -a "$OUT/result.txt"
case "$rel" in "3: "*) ;; *) echo "FAIL S2: the server listed $rel" | tee -a "$OUT/result.txt"; fail=1;; esac

# --- the film page (sports-page.sh's R4 setup: the stand-in is the Marquee server, movielib on)
film() {
    $A shell am force-stop $PKG; $A logcat -c
    $A shell am start -n $HOME_ACT --es testStremio $B/api --es testServer $B >/dev/null; sleep 3
    $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'The Shawshank Redemption'" >/dev/null
    waitnode "Download" 12; sleep 1.5; dump "$1"
    press_icon Download
    waitnode '.*Saves to.*|.*(from your indexers|failed|nothing on your indexers).*' 20; sleep 1; dump "$1-panel"
    texts | grep -E 'indexers|Saves to' | head -1
}
picture() { python3 -I - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
best, out = 0, ""
for n in ET.parse(sys.argv[1]).iter("node"):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds", "[0,0][0,0]")))
    if x1 >= 150 and x2 <= 1100 and n.get("class", "").endswith("ImageView") and not n.get("content-desc") and x2 - x1 > best: best, out = x2 - x1, "%d,%d,%d,%d" % (x1, y1, x2, y2)
print(out)
PY
}
t=$(date +%s)
fline=$(film film); fic=$(icons "$OUT/film.xml"); fbox=$(picture "$OUT/film.xml")
res S5 $(echo "$s5r" | grep -qF 'Saves to Jellyfin · Sports' && echo "$fline" | grep -qF 'Saves to Jellyfin · Movies' && echo 1 || echo 0) "replay: '$s5r'; film: '$fline'"

has() { echo ",$fic," | grep -qF ",$1,"; }
same="no main build given"; ok6=1
if [ -n "$MAIN_APK" ]; then
    $A install -r "$MAIN_APK" >/dev/null
    mline=$(film film-main); mic=$(icons "$OUT/film-main.xml"); mbox=$(picture "$OUT/film-main.xml")
    $A install -r "$APK" >/dev/null
    ban=$(python3 -I - "$OUT/film.png" "$OUT/film-main.png" "$fbox" "$mbox" "$OUT" <<'PY'
import sys
from PIL import Image, ImageChops, ImageStat
a, b = Image.open(sys.argv[1]).convert("RGB"), Image.open(sys.argv[2]).convert("RGB")
box = tuple(map(int, sys.argv[3].split(",")))
ca, cb = a.crop(box), b.crop(box); ca.save(sys.argv[5] + "/film-header.png"); cb.save(sys.argv[5] + "/film-main-header.png")
d = max(ImageStat.Stat(ImageChops.difference(ca, cb)).mean)
print("%d branch=[%s] main=[%s] mean pixel difference=%.2f" % (sys.argv[3] == sys.argv[4] and d < 2, sys.argv[3], sys.argv[4], d))
PY
)
    stripped=$(echo "$fline" | sed 's/  ·  Saves to Jellyfin · Movies$//')
    ok6=$([ "${ban%% *}" = 1 ] && [ "$fic" = "$mic" ] && [ "$stripped" = "$mline" ] && echo 1 || echo 0)
    same="main icons='$mic'; banner ${ban#* }; panel line branch='$fline' main='$mline'"
fi
res S6 $(has Download && has "Thumbs up" && has "Thumbs down" && has "More like this" && [ "$ok6" = 1 ] && echo 1 || echo 0) "icons='$fic'; $same ($(( $(date +%s) - t )) s)"

$A shell am force-stop $PKG
$A logcat -d > "$OUT/logcat.txt" 2>/dev/null
cp "$WORK/standin.log" "$OUT/standin.log"; cp "$WORK/sportlib.log" "$OUT/sportlib.log"; cp "$WORK/ms.log" "$OUT/server.log"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
