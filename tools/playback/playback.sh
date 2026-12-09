#!/usr/bin/env bash
# The six agreed checks of PR #78 / marquee-server#22 on the emulator, under 2 minutes (debug build, run by
# .github/workflows/playback.yml). A 2 min test film plays through Play.start as Breaking Bad S1 episodes
# (HomeActivity's debug test hook), starting at 1:01 (past the 60 s floor) for 8 s; a stand-in Marquee
# server notes the reports; the title page offers two debug-only test sources.
#  C1 live local spot kept on Back, Home, TV off, app killed, pause then Home
#  C2 the show page marks in-progress episodes, Resume starts at the spot
#  C3 Mark as watched clears the bar and the spot
#  C4 the source used last is picked again and carries WILL PLAY
#  C5 the TV reports playing, paused and stopped to the server
#  C6 an Extended file keeps its own spot
set -x
OUT=${OUT:-playback}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
FILES=$!
python3 "$(dirname "$0")/standin.py" "$WORK/posts.txt" </dev/null >/dev/null 2>&1 &
STAND=$!
trap 'kill $FILES $STAND 2>/dev/null' EXIT
sleep 1
URL="http://10.0.2.2:8096/test.mp4"
log() { echo "$*" | tee -a "$OUT/result.txt"; }
spots() { $A exec-out run-as $PKG cat databases/marquee.db > "$OUT/marquee.db" 2>/dev/null; python3 -I tools/screens/store.py "$OUT/marquee.db" spots ""; }
spot() { $A exec-out run-as $PKG cat databases/marquee.db > "$OUT/marquee.db" 2>/dev/null; python3 -I tools/screens/store.py "$OUT/marquee.db" spot "" "tt0903747:1:$1" | awk '{print int($1 / 1000)}'; }
# play EP [FILE] [FROM_MS]: FROM_MS "" resumes where the TV kept it
play() { $A shell am start -n $HOME_ACT --es testPlay "$URL" --ei testEp "$1" ${2:+--es testFile "$2"} ${3:+--el testFrom "$3"} >/dev/null; sleep 8; }
fresh() { $A shell am force-stop $PKG; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null; }
check() { local s; s=$(spot "$1"); if [ "$s" -ge 61 ]; then log "PASS C1 E$1 $2: kept at ${s}s"; else log "FAIL C1 E$1 $2: kept ${s}s"; fi; }
sub() { python3 -c "
import re,sys,html
t=[html.unescape(m) for m in re.findall(r'text=\"([^\"]*)\"',open(sys.argv[1]).read())]
for i,v in enumerate(t):
    if v.startswith('E$1  ·') and i+1<len(t): print(t[i+1]); break
" "$2"; }

$A shell am start -n $HOME_ACT --es testServer "http://10.0.2.2:8097" --es testSources "http://10.0.2.2:8096" >/dev/null; sleep 3
T0=$(date +%s)
# C1
fresh; play 1 "" 61000; $A shell input keyevent 4; sleep 1; check 1 Back
fresh; play 2 "" 61000; $A shell input keyevent 3; sleep 1; check 2 Home
fresh; play 3 "" 61000; $A shell input keyevent 223; sleep 1; check 3 Sleep; $A shell input keyevent 224
fresh; play 4 "" 61000; $A shell am force-stop $PKG; check 4 Killed
fresh; play 5 "" 61000; $A shell input keyevent 85; sleep 1; $A shell input keyevent 3; sleep 1; check 5 Pause+Home
# C6
fresh; play 6 test.Extended.1080p.mp4 61000; $A shell input keyevent 4; sleep 1
sp=$(spots)
case "$sp" in *"tt0903747:1:6#EXTENDED"*) e=1;; *) e=0;; esac
case "$sp" in *'"tt0903747:1:6"'*) p=1;; *) p=0;; esac
if [ $e = 1 ] && [ $p = 0 ]; then log "PASS C6: Extended keeps its own spot, plain cut untouched"; else log "FAIL C6: extended=$e plain=$p"; fi
# C2 resume (and C4 setup: E1 now played from the 720p source, the newest spot)
before=$(spot 1)
fresh; play 1 test.720p.mp4 ""; $A shell input keyevent 4; sleep 1
after=$(spot 1)
if [ "$after" -ge "$before" ] && [ "$before" -ge 61 ]; then log "PASS C2 resume: E1 went on from ${before}s to ${after}s"; else log "FAIL C2 resume: ${before}s then ${after}s"; fi
# C2 bars, C4 source: the show page opens on E1
fresh; $A shell am start -n $HOME_ACT --ez testOpen true >/dev/null
for i in 1 2 3 4 5 6; do sleep 1; dump > "$OUT/show.xml"; grep -q 'left' "$OUT/show.xml" && grep -q '720p' "$OUT/show.xml" && break; done
grep -o 'text="[^"]*"' "$OUT/show.xml" | grep -v 'text=""' | sed -n '/text="Sources"/,$p'
$A shell run-as $PKG cat shared_prefs/marquee.xml | grep -o 'last_source:tt0903747:1:1">[^<]*'
$A exec-out screencap -p > "$OUT/show.png"
bars=0; for n in 1 2 3 4 5; do case "$(sub $n "$OUT/show.xml")" in *left*) bars=$((bars+1));; esac; done
if [ $bars = 5 ]; then log "PASS C2 bars: E1-E5 say left"; else log "FAIL C2 bars: $bars of 5 say left"; fi
# C4: the card list puts WILL PLAY in the tags just above the file name, so the next file name after it is the one that plays
wp=$(python3 -c "
import re,sys,html
t=[html.unescape(m) for m in re.findall(r'text=\"([^\"]*)\"',open(sys.argv[1]).read())]
i=t.index('WILL PLAY') if 'WILL PLAY' in t else -1
print(next((v for v in t[i:] if v.endswith('.mp4')),'') if i>=0 else '')
" "$OUT/show.xml")
if [ "$wp" = test.720p.mp4 ]; then log "PASS C4: the last used source (720p) carries WILL PLAY"; else log "FAIL C4: WILL PLAY on '$wp'"; fi
# C3 Mark as watched on E1 (focused): hold OK; the menu is its own window and opens on its first entry,
# so one dump gives how many Downs reach the entry
$A shell input keyevent --longpress 23; sleep 1
dump > "$OUT/menu.xml"
downs=$(python3 -c "
import re,sys,html
t=[html.unescape(m) for m in re.findall(r'text=\"([^\"]*)\"',open(sys.argv[1]).read())]
t=[v for v in t if v]
print(t.index('Mark as watched') if 'Mark as watched' in t else -1)
" "$OUT/menu.xml")
if [ "$downs" -ge 0 ]; then
  for i in $(seq 1 "$downs"); do $A shell input keyevent 20; done
  $A shell input keyevent 23; sleep 2
fi
dump > "$OUT/marked.xml"
s1=$(sub 1 "$OUT/marked.xml"); k1=$(spot 1)
case "$s1" in *left*) b=1;; *) b=0;; esac
if [ "$downs" -ge 0 ] && [ $b = 0 ] && [ "$k1" = 0 ]; then log "PASS C3: E1 bar and spot gone"; else log "FAIL C3: menu entry=$downs bar=$b ('$s1') spot=${k1}s"; fi
# C5
grep '/trakt/playing' "$WORK/posts.txt" > "$OUT/reports.txt" 2>/dev/null
c5=""; for st in playing paused stopped; do grep -q "\"state\":\"$st\"" "$OUT/reports.txt" || c5="$c5 $st"; done
if [ -z "$c5" ]; then log "PASS C5: playing, paused and stopped reports reached the server"; else log "FAIL C5: missing$c5"; fi
log "test took $(( $(date +%s) - T0 )) s"
spots > "$OUT/spots.json"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
