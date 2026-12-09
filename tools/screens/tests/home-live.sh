#!/usr/bin/env bash
# Home opens on Continue watching, and the Live TV row of recent channels (Bikram, 2026-11-30). Four agreed checks, under 2 minutes:
#  C1 Home cold-opened (with the splash, as on the TV): the remote is on the first Continue watching card, that row at the top
#  C2 three channels watched (C3 newest, then C1, C2): a "Live TV" row right under Continue watching, cards Channel 3, 1, 2
#  C3 Down, Right, OK (the second Live TV card): Live TV plays Channel 1 (the player in front, Channel 1 now the newest watched)
#  C4 no channels watched: Home has no Live TV row
# Read from uiautomator dumps and the app's own prefs (debug build, run-as). Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=20 -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$WORK/test.mp4"
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
BASE="http://10.0.2.2:8096"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/home-live-$1.xml"; }
# the dump's rows: "title|card,card,...|focused card" per row, top to bottom (row titles end in their count, "My List   4")
rows() { python3 - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
nodes = []
for m in re.finditer(r'<node [^>]*>', x):
    n = m.group(0)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if not b: continue
    t = re.search(r' text="([^"]*)"', n).group(1); d = re.search(r'content-desc="([^"]*)"', n).group(1)
    nodes.append((int(b.group(2)), int(b.group(1)), t, d, 'focused="true"' in n))
titles = sorted((y, re.sub(r'\s+\d+$', '', t), x0) for y, x0, t, d, f in nodes if re.match(r'^.+   \d+$', t))
for i, (y, name, tx) in enumerate(titles):
    end = titles[i + 1][0] if i + 1 < len(titles) else 10**6
    # the side menu's words share the rows' height: only what starts at or right of the row's title counts
    cards = sorted((x0, d, f) for yy, x0, t, d, f in nodes if d and y < yy < end and x0 >= tx - 40)
    print(name + "|" + ",".join(d for _, d, _ in cards) + "|" + ",".join(d for _, d, f in cards if f))
PY
}
# a pref's first line (the XML keeps newlines as &#10;)
pref() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | grep "name=\"$1\"" | sed 's/.*">//; s/<\/string>//; s/&#10;.*//'; }
cold() { $A shell am force-stop $PKG; sleep 1; $A shell am start -n $HOME_ACT --ez testSplash true >/dev/null; sleep "$1"; }

# seed: the Continue watching row and the playlist with three channels watched
$A shell am start -n $HOME_ACT --ez testLibrary true --es testLive "$BASE" >/dev/null; sleep 4
T1=$(date +%s)

# C1, C2: cold open with the splash, read once every row is in
cold 14; dump c1
R=$(rows); echo "$R"
first=$(echo "$R" | head -1)
case "$first" in "Continue watching|"*"|Breaking Bad") res C1 1 "top row: $first";; *) res C1 0 "top row: '$first'; focused anywhere: $(grep -o 'content-desc="[^"]*"[^>]*focused="true"' "$WORK/u.xml" | head -1)";; esac
second=$(echo "$R" | sed -n 2p)
case "$second" in "Live TV|Channel 3,Channel 1,Channel 2|"*) res C2 1 "row under it: $second";; *) res C2 0 "rows: $(echo "$R" | cut -d'|' -f1-2 | tr '\n' ';')";; esac
$A exec-out screencap -p > "$OUT/home-live-c1c2.png"

# C3: Down to the Live TV row, Right to its second card, OK
for k in 20 22 23; do $A shell input keyevent $k; sleep 0.6; done
sleep 4
top=$($A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity')
newest=$(pref live_recent | head -1)
$A exec-out screencap -p > "$OUT/home-live-c3.png"
case "$top" in *PlayerActivity*) [ "$newest" = "US News|c1" ] && ok=1 || ok=0;; *) ok=0;; esac
res C3 $ok "front: $(echo "$top" | grep -o '[A-Za-z]*Activity' | tail -1) / newest watched: '$newest'"

# C4: no channels watched
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testLive "$BASE" --es testLiveRecent none >/dev/null; sleep 2
cold 14; dump c4
R=$(rows); echo "$R"
if echo "$R" | grep -q '^Continue watching|' && ! echo "$R" | grep -q '^Live TV|'; then res C4 1 "rows: $(echo "$R" | cut -d'|' -f1 | tr '\n' ';')"; else res C4 0 "rows: $(echo "$R" | cut -d'|' -f1 | tr '\n' ';')"; fi

echo "test took $(( $(date +%s) - T1 )) s (setup $(( T1 - T0 )) s)" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
