#!/usr/bin/env bash
# A downloaded sports replay shows as a Jellyfin source on its page (PR 344; Bikram tapped "Add it", 2026-12-07),
# stand-ins only, each check under 2 minutes:
#  - tools/screens/sports-live-standin.py, DETAIL=1: the Stremio API with SerioussportSync's Abu Dhabi Grand Prix replay
#    (2025-12-07) and a Cinemeta-like film (tt0111161); also the Marquee server for the film page (sports-download.sh)
#  - tools/screens/sportlib-standin.py, FILE=1: event 169 (the Abu Dhabi race) has its file,
#    "/data/sports/Formula 1/Season 2026/Abu.mkv" (POST /test/file turns it off for L2)
#  - tools/screens/jellyfin-standin.py: an Episode with that Path (1080p mp4 MediaSource) and The Shawshank Redemption
#    (IMDb tt0111161); /Videos/{id}/stream.mp4 serves a test mp4. The app signs in with "testJellyfin" (as home-hub.sh)
#  - marquee-server built from this tree, sportlib_URL at the stand-in
# The replay is opened by remote: Sports > RERUNS > F1 > Abu Dhabi Grand Prix. Prints PASS/FAIL per check.
#  L1 with the file imported, the replay page's first source card is the Jellyfin copy (its chip JELLYFIN, 1080p);
#     the server's /sportlib/event answer carries hasFile true and that filePath
#  L2 with hasFile false: no Jellyfin card, Download shows
#  L3 OK on the Jellyfin card plays it: the player opens and the stand-in Jellyfin serves the test mp4
#     (/Videos/jf-abu/stream.mp4, bytes sent)
#  L4 the film page (tt0111161) lists its Jellyfin copy first; with MAIN_APK set, main lists the same Jellyfin card
set -u
OUT=${OUT:-sports-library}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
MAIN_APK=${MAIN_APK:-}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18581}; sportlib=${sportlib:-18582}; SERVER=${SERVER:-18583}; JF=${JF:-18584}
ffmpeg -loglevel error -y -f lavfi -i "color=c=gray:s=1280x720" -frames:v 1 "$WORK/event.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=black@0.0:s=400x150,format=rgba" -frames:v 1 "$WORK/blank.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=teal:s=1280x720" -frames:v 1 "$WORK/film.png"
ffmpeg -loglevel error -y -f lavfi -i "color=c=white:s=480x120" -frames:v 1 "$WORK/film-logo.png"
ffmpeg -loglevel error -y -f lavfi -i testsrc=size=1280x720:rate=25:duration=60 -f lavfi -i sine=frequency=440:duration=60 \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -movflags +faststart "$WORK/test.mp4"
DETAIL=1 python3 -I "$ROOT/tools/screens/sports-live-standin.py" $PORT "$WORK/standin.log" "$WORK" & P1=$!
FILE=1 python3 -I "$ROOT/tools/screens/sportlib-standin.py" $sportlib "$WORK/sportlib.log" & P2=$!
python3 -I "$ROOT/tools/screens/jellyfin-standin.py" $JF "$WORK/jellyfin.log" "$WORK/test.mp4" & P4=$!
(cd "$ROOT/server" && go build -o "$WORK/ms" ./cmd/marquee-server) || { echo "FAIL setup: server build"; exit 1; }
mkdir -p "$WORK/data"
SERVER_DATA="$WORK/data" SERVER_LISTEN=127.0.0.1:$SERVER sportlib_URL=http://127.0.0.1:$sportlib sportlib_API_KEY=test SCRUB_ENABLED=false \
  "$WORK/ms" > "$WORK/ms.log" 2>&1 & P3=$!
trap 'kill $P1 $P2 $P3 $P4 2>/dev/null' EXIT
B=http://10.0.2.2:$PORT; S=http://10.0.2.2:$SERVER; LS=http://127.0.0.1:$SERVER; J=http://10.0.2.2:$JF
sleep 1
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeSports:D 2>/dev/null; }
panel() { log | grep -F "panel: " | tail -1 | sed 's#.*panel: ##'; }
waitpanel() { local p="" u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do p=$(panel); case "$p" in *"$1"*) break;; esac; sleep 0.3; done; echo "$p"; }
key() { $A shell input keyevent "$1"; sleep "${2:-0.35}"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
texts() { python3 -I -c 'import re,sys; x=open(sys.argv[1],encoding="utf-8",errors="ignore").read(); print("\n".join(t for t in re.findall(r"(?:text|content-desc)=\"([^\"]+)\"", x)))' "$WORK/u.xml"; }
focused() { dump; python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    if 'focused="true"' in n:
        t = re.search(r' text="([^"]*)"', n); d = re.search(r'content-desc="([^"]*)"', n)
        v = (d.group(1) if d else "") or (t.group(1) if t else "")
        if v: print(v); break
PY
}
front() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -o '[A-Za-z]*Activity' | tail -1; }
waitnode() { local u=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$u" ]; do dump; texts | grep -qxE "$1" && return 0; sleep 0.4; done; return 1; }
icons() { python3 -I - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
out = []
for n in ET.parse(sys.argv[1]).iter("node"):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds", "[0,0][0,0]")))
    if x1 >= 150 and x2 <= 1100 and x2 > x1 and n.get("class", "").endswith("ImageView") and n.get("content-desc"): out.append(n.get("content-desc"))
print(",".join(out))
PY
}
# one line per source card on screen, top first: "<card description> :: <every text in it>" (providers.sh's reader)
cards() { python3 -I -c '
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).iter("node"):
    d = n.get("content-desc", "")
    if re.match(r"^(4K|\d+p|\?) ", d):
        print(d + " :: " + "|".join(m.get("text") for m in n.iter("node") if m.get("text")))
' "$1"; }
# waits up to $2 s for a source card whose line matches $1 (grep -E); prints the cards
waitcard() { local u=$(( $(date +%s) + $2 )) c=""; while [ "$(date +%s)" -lt "$u" ]; do dump; c=$(cards "$WORK/u.xml"); echo "$c" | grep -qE "$1" && break; sleep 0.5; done; echo "$c"; }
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
start_home() { $A shell am force-stop $PKG; $A logcat -c
    $A shell am start -n $HOME_ACT --es testStremio $B/api --es testServer $S --es testJellyfin $J --es page sports >/dev/null
    waitpanel "> RERUNS=4 @" 25 >/dev/null; }
evq="league=f1&day=2025-12-07&name=Abu%20Dhabi%20Grand%20Prix"

$A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null

# --- L1: the file is in, its Jellyfin copy is the first card
t=$(date +%s)
sev=$(curl -s "$LS/sportlib/event?$evq")
start_home; open_replay
c1=$(waitcard 'JELLYFIN' 20); dump l1-replay
first=$(echo "$c1" | head -1)
srch=$(grep -E '^GET /Users/u1/Items\?' "$WORK/jellyfin.log" | grep -o 'SearchTerm=[^&]*' | paste -sd, -)
res L1 $(echo "$first" | grep -qE '^1080p .*JELLYFIN' && echo "$sev" | grep -q '"hasFile":true' && echo "$sev" | grep -qF '"filePath":"/data/sports/Formula 1/Season 2026/Abu.mkv"' && echo 1 || echo 0) \
  "server /sportlib/event -> $sev; Jellyfin searched: $srch; cards top first: $(echo "$c1" | paste -sd'#' - | sed 's/#/ ## /g') ($(( $(date +%s) - t )) s)"

# --- L3: OK on the Jellyfin card plays it
t=$(date +%s)
on=""; for _ in $(seq 1 12); do on=$(focused); echo "$on" | grep -qE '^1080p ' && echo "$on" | grep -qiE 'jellyfin|abu' && break; key 20 0.5; done
echo "L3 focus before OK: '$on'" >> "$OUT/result.txt"
mark=$(wc -l < "$WORK/jellyfin.log")
key 23 1
n=0; while [ $n -lt 30 ]; do [ "$(front)" = PlayerActivity ] && break; sleep 0.3; n=$((n + 1)); done
pl=$(front); sleep 5; dump l3-player
st=$(tail -n +"$((mark + 1))" "$WORK/jellyfin.log" | grep -E '^(GET /Videos|STREAM)' | paste -sd, -)
host=$($A logcat -d 2>/dev/null | grep -oE 'early start .* host [0-9.]+' | tail -1)
sent=$(tail -n +"$((mark + 1))" "$WORK/jellyfin.log" | awk '$1=="STREAM" && $2=="jf-abu" {s+=$3} END {print s+0}')
res L3 $([ "$pl" = PlayerActivity ] && [ "$sent" -gt 0 ] && echo 1 || echo 0) \
  "focused '$on'; front '$pl'; Jellyfin stand-in: $st; bytes sent $sent; player log: '$host' ($(( $(date +%s) - t )) s)"
key 4 1

# --- L2: no file, no Jellyfin card, Download back
t=$(date +%s)
curl -s -X POST -d '{"on": false}' -H 'Content-Type: application/json' 127.0.0.1:$sportlib/test/file >/dev/null
sev2=$(curl -s "$LS/sportlib/event?$evq")
start_home; open_replay
waitnode "Download" 15; sleep 3; dump l2-replay
c2=$(cards "$OUT/l2-replay.xml"); ic2=$(icons "$OUT/l2-replay.xml")
res L2 $(! echo "$c2" | grep -q 'JELLYFIN' && echo ",$ic2," | grep -q ',Download,' && echo "$sev2" | grep -q '"hasFile":false' && echo 1 || echo 0) \
  "server -> $sev2; icons '$ic2'; cards: '$(echo "$c2" | paste -sd'#' - | sed 's/#/ ## /g')' ($(( $(date +%s) - t )) s)"

# --- L4: a film's library copy, as on main
film() {
    $A shell am force-stop $PKG; $A logcat -c
    $A shell am start -n $HOME_ACT --es testStremio $B/api --es testServer $B --es testJellyfin $J >/dev/null; sleep 3
    $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'The Shawshank Redemption'" >/dev/null
    waitcard 'JELLYFIN' 20 >/dev/null; sleep 1; dump "$1"
    cards "$OUT/$1.xml" | head -1
}
t=$(date +%s)
f1=$(film l4-film)
same="no main build given"; ok4=1
if [ -n "$MAIN_APK" ]; then
    $A install -r "$MAIN_APK" >/dev/null
    fm=$(film l4-film-main)
    $A install -r "$APK" >/dev/null
    ok4=$([ "$f1" = "$fm" ] && echo 1 || echo 0); same="main's first card '$fm'"
fi
res L4 $(echo "$f1" | grep -qE '^1080p .*JELLYFIN' && [ "$ok4" = 1 ] && echo 1 || echo 0) "branch's first card '$f1'; $same ($(( $(date +%s) - t )) s)"

$A shell am force-stop $PKG
$A logcat -d > "$OUT/logcat.txt" 2>/dev/null
for f in standin sportlib jellyfin; do cp "$WORK/$f.log" "$OUT/$f.log"; done; cp "$WORK/ms.log" "$OUT/server.log"
echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
