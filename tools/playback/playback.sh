#!/usr/bin/env bash
# Every way playback can end, on the emulator (debug build, run by .github/workflows/playback.yml).
# A 5 min test film plays through Play.start as Breaking Bad S1 E1..E5 (HomeActivity's debug test hook),
# each ended a different way after about 75 s; then the kept spots are read from the app's prefs and the
# show page is checked: a bar per episode, Mark as watched, the source used last and WILL PLAY.
set -x
OUT=${OUT:-playback}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
WORK=$(mktemp -d)
mkdir -p "$OUT"
ffmpeg -loglevel error -f lavfi -i testsrc=size=1280x720:rate=25:duration=300 -c:v libx264 -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
sleep 2
URL="http://10.0.2.2:8096/test.mp4"
log() { echo "$*" | tee -a "$OUT/result.txt"; }
spots() { $A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | tr '>' '\n' | grep -A1 'name="watch_spots"' | tail -1 | sed 's/&quot;/"/g'; }
spot() { spots | python3 -c "import json,sys,html; t=html.unescape(sys.stdin.read().split('<')[0]); d=json.loads(t or '{}'); s=d.get('tt0903747:1:$1'); print(int(s['ms']/1000) if s else 0)"; }
play() { $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testPlay "$URL" --ei testEp "$1" >/dev/null; sleep 78; }
fresh() { $A shell am force-stop $PKG; sleep 1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null; }
check() { local s; s=$(spot "$1"); if [ "$s" -ge 60 ]; then log "PASS E$1 $2: kept at ${s}s"; else log "FAIL E$1 $2: kept ${s}s"; fi; }

# 1 Back
fresh; play 1; $A shell input keyevent 4; sleep 3; check 1 Back
# 2 Home
fresh; play 2; $A shell input keyevent 3; sleep 3; check 2 Home
# 3 TV sleeps, then wakes
fresh; play 3; $A shell input keyevent 223; sleep 5; check 3 Sleep; $A shell input keyevent 224; sleep 3
# 4 app killed while playing
fresh; play 4; $A shell am force-stop $PKG; sleep 2; check 4 Killed
# 5 pause, then leave with Home
fresh; play 5; $A shell input keyevent 85; sleep 3; $A shell input keyevent 3; sleep 3; check 5 Pause+Home

# resume: E1 again starts where it was kept (the player is given startMs)
fresh; before=$(spot 1)
$A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testPlay "$URL" --ei testEp 1 >/dev/null; sleep 8
$A exec-out screencap -p > "$OUT/resume-e1.png"
$A shell input keyevent 4; sleep 3
after=$(spot 1); if [ "$after" -ge "$before" ]; then log "PASS resume E1: from ${before}s, kept ${after}s"; else log "FAIL resume E1: from ${before}s, kept ${after}s"; fi

# the show page: a bar ("left") on each of E1..E5
fresh; $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --ez testOpen true >/dev/null; sleep 25
$A exec-out screencap -p > "$OUT/show.png"
UI=$(dump); echo "$UI" > "$OUT/show.xml"
for e in 1 2 3 4 5; do
  line=$(echo "$UI" | tr '>' '\n' | grep -o "text=\"E$e  ·[^\"]*\"" | head -1)
  sub=$(python3 - "$OUT/show.xml" "$e" <<'PY'
import re,sys,html
x=open(sys.argv[1]).read(); e=sys.argv[2]
t=[html.unescape(m) for m in re.findall(r'text="([^"]*)"',x)]
for i,v in enumerate(t):
    if v.startswith("E%s  ·"%e):
        print(t[i+1] if i+1<len(t) else ""); break
PY
)
  case "$sub" in *left*) log "PASS show E$e bar: $sub";; *) log "FAIL show E$e bar: '$sub'";; esac
done

# Mark as watched on E1: hold OK on its row, pick the entry
tap_text() { python3 - "$1" "$2" <<'PY'
import re,sys
x=open(sys.argv[1]).read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    if ('text="%s"'%sys.argv[2]) in n or ('content-desc="%s"'%sys.argv[2]) in n:
        b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups(); b=list(map(int,b))
        print((b[0]+b[2])//2,(b[1]+b[3])//2); break
PY
}
# move focus onto E1 (the rows start on the episode you are on)
for i in 1 2 3 4 5 6; do $A shell input keyevent 19; sleep 0.4; done
dump > "$OUT/show-top.xml"
$A shell input keyevent --longpress 23; sleep 2
dump > "$OUT/quick.xml"; $A exec-out screencap -p > "$OUT/quick.png"
xy=$(tap_text "$OUT/quick.xml" "Mark as watched")
if [ -n "$xy" ]; then
  # walk the quick menu to the entry with the remote
  for i in 1 2 3 4 5; do
    dump > "$OUT/q.xml"; f=$(tr '>' '\n' < "$OUT/q.xml" | grep 'focused="true"' | grep -o 'text="[^"]*"\|content-desc="[^"]*"' | head -2 | tr '\n' ' ')
    case "$f" in *"Mark as watched"*) break;; esac; $A shell input keyevent 20; sleep 0.5
  done
  $A shell input keyevent 23; sleep 3
  UI=$(dump); echo "$UI" > "$OUT/after-mark.xml"; $A exec-out screencap -p > "$OUT/after-mark.png"
  sub=$(python3 - "$OUT/after-mark.xml" <<'PY'
import re,sys,html
t=[html.unescape(m) for m in re.findall(r'text="([^"]*)"',open(sys.argv[1]).read())]
for i,v in enumerate(t):
    if v.startswith("E1  ·"): print(t[i+1]); break
PY
)
  case "$sub" in *left*) log "FAIL mark E1: still '$sub'";; *) log "PASS mark E1: '$sub'";; esac
  w=$($A shell run-as $PKG cat shared_prefs/marquee.xml | grep -c 'tt0903747:1:1')
  log "mark E1 in prefs: $w lines name it (watched_eps)"
else
  log "FAIL mark E1: no Mark as watched entry"
fi
$A shell input keyevent 4; sleep 1
# source memory: E6 (no spot), pick its SECOND source, come back: it says "last used" and carries WILL PLAY
fresh; $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --ez testOpen true >/dev/null; sleep 25
for i in 1 2 3 4 5 6 7 8 9 10; do $A shell input keyevent 20; sleep 0.3; done
dump > "$OUT/e-low.xml"
$A shell input keyevent 22; sleep 2; $A shell input keyevent 22; sleep 1; $A shell input keyevent 20; sleep 1
dump > "$OUT/src-focus.xml"; $A exec-out screencap -p > "$OUT/src-focus.png"
$A shell input keyevent 23; sleep 6; $A shell input keyevent 4; sleep 2; $A shell input keyevent 4; sleep 4
UI=$(dump); echo "$UI" > "$OUT/src-after.xml"; $A exec-out screencap -p > "$OUT/src-after.png"
case "$UI" in *"last used"*) log "PASS source: Plays line says last used";; *) log "FAIL source: no 'last used'";; esac
case "$UI" in *"WILL PLAY"*) log "PASS WILL PLAY shown";; *) log "FAIL WILL PLAY missing";; esac
spots > "$OUT/spots.json"
$A shell run-as $PKG cat shared_prefs/marquee.xml | grep -o 'last_source:[^"]*' > "$OUT/last-sources.txt"
# One spot per cut: E8 played as an Extended file keeps its spot under "#EXTENDED", not the plain cut
fresh; $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testPlay "$URL" --ei testEp 8 --es testFile "test.Extended.1080p.mp4" >/dev/null; sleep 78
$A shell input keyevent 4; sleep 3
sp=$(spots)
case "$sp" in *"tt0903747:1:8#EXTENDED"*) log "PASS cut: Extended keeps its own spot";; *) log "FAIL cut: no Extended spot";; esac
case "$sp" in *'"tt0903747:1:8"'*) log "FAIL cut: plain cut got the Extended spot";; *) log "PASS cut: plain cut untouched";; esac
# Reports to the Marquee server (a stand-in that notes every POST): every 10 s while playing, then paused, then stopped
python3 "$(dirname "$0")/standin.py" "$WORK/posts.txt" </dev/null >/dev/null 2>&1 &
STAND=$!
sleep 2
fresh; $A shell am start -n $PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity --es testServer "http://10.0.2.2:8097" >/dev/null; sleep 5
fresh; play 7; sleep 10; $A shell input keyevent 85; sleep 3; $A shell input keyevent 4; sleep 4
grep '/trakt/playing' "$WORK/posts.txt" > "$OUT/reports.txt" 2>/dev/null
n=$(grep -c '"episode":7.*"state":"playing"\|"state":"playing".*"episode":7' "$OUT/reports.txt")
if [ "$n" -ge 2 ]; then log "PASS server: $n playing reports for E7"; else log "FAIL server: $n playing reports for E7"; fi
grep -q '"state":"paused"' "$OUT/reports.txt" && log "PASS server: paused report" || log "FAIL server: no paused report"
grep -q '"state":"stopped"' "$OUT/reports.txt" && log "PASS server: stopped report" || log "FAIL server: no stopped report"
kill $STAND 2>/dev/null
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
