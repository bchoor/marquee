#!/usr/bin/env bash
# Total runtime in the player (thread "Show total runtime in the player", 2026-11-30): under 2 minutes.
# A 2 min test film plays as Breaking Bad S1 E1 (testPlay), then as a film (testMovie); each is paused so the
# controls show, and a screenshot is taken (printed as base64 in the job log). On main (the before) the line
# under the title reads only "S1 E1" for the episode and is hidden for the film.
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
shot() {
  adb shell input keyevent 127; sleep 2   # pause: the controls show
  adb exec-out screencap -p > "$OUT/$1.png"
  echo "--- PNG $1.png ---"; base64 -w 100 "$OUT/$1.png"; echo "--- END PNG ---"
}
case_run() { # NAME EXTRAS...: a video on screen makes view dumps fail, so the screenshot is the result
  local name=$1; shift
  adb shell am force-stop $P
  adb shell am start -n $HOME_ACT "$@" >/dev/null
  sleep 12
  shot "$name"
}
case_run C1-episode --es testPlay "$URL" --ei testEp 1 --el testFrom 5000
case_run C2-film --es testMovie tt0000001 --es testMovieUrl "$URL" --el testFrom 5000
adb shell am force-stop $P
echo "test_s=$(( $(date +%s) - t0 ))" >> "$OUT/times.txt"
