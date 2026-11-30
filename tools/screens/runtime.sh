#!/usr/bin/env bash
# Total runtime in the player (thread "Show total runtime in the player", 2026-11-30): under 2 minutes.
# A 2 min test film plays as Breaking Bad S1 E1 (testPlay), then as a film (testMovie); each is paused so the
# controls show, and the view tree is read:
#  C1 episode: the line under the title reads "S1 E1 · 2m"
#  C2 film: the line under the title reads "2m"
#  C3 the bottom right label still reads -m:ss with no total
#  C4 the top line fits on one line (no ellipsis): screenshot per case
set -u
OUT=${OUT:-runtime}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=com.bchoor.marquee
HOME_ACT=$P/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
t0=$(date +%s)
adb install -r "$APK" >/dev/null
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
FILES=$!
trap 'kill $FILES 2>/dev/null' EXIT
sleep 1
URL="http://10.0.2.2:8096/test.mp4"
log() { echo "$*" | tee -a "$OUT/result.txt"; }
# id TEXT: the text of the view with that resource id, from the view tree
read_id() { python3 -c "
import re,sys,html
x=open(sys.argv[1]).read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    if 'resource-id=\"$P:id/'+sys.argv[2]+'\"' in n:
        print(html.unescape(re.search(r' text=\"([^\"]*)\"', n).group(1))); break
" "$1" "$2"; }
shot() {
  adb shell input keyevent 127; sleep 2   # pause: the controls show
  adb shell rm -f /sdcard/u.xml; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml "$OUT/$1.xml" >/dev/null 2>&1
  adb exec-out screencap -p > "$OUT/$1.png"
}
case_run() { # NAME WANT_TOP EXTRAS...
  local name=$1 want=$2; shift 2
  adb shell am force-stop $P
  adb shell am start -n $HOME_ACT "$@" >/dev/null
  sleep 12
  shot "$name"
  local top left
  top=$(read_id "$OUT/$name.xml" top_title_episode)
  left=$(read_id "$OUT/$name.xml" time_left)
  [ "$top" = "$want" ] && log "PASS $name top line: '$top'" || log "FAIL $name top line: '$top' (want '$want')"
  [[ "$left" =~ ^-[0-9]+:[0-9][0-9]$ ]] && log "PASS C3 $name bottom right: '$left'" || log "FAIL C3 $name bottom right: '$left'"
  case "$top" in *…*|*...*) log "FAIL C4 $name ellipsis: '$top'";; *) log "PASS C4 $name one line, no ellipsis ($OUT/$name.png)";; esac
}
case_run C1-episode "S1 E1 · 2m" --es testPlay "$URL" --ei testEp 1 --el testFrom 5000
case_run C2-film "2m" --es testMovie tt0000001 --es testMovieUrl "$URL" --el testFrom 5000
adb shell am force-stop $P
echo "test_s=$(( $(date +%s) - t0 ))" >> "$OUT/times.txt"
{ echo "### Runtime check"; echo '```'; cat "$OUT/result.txt"; echo '```'; } > "$OUT/summary.md"
