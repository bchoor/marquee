#!/usr/bin/env bash
# Projectivy Launcher shows Marquee Watch Next cards (Bikram, 2026-11-29: test on the emulator first). Classic
# Android TV emulator, not Google TV. The launcher APK is fetched from the developer GitHub release and checked by
# sha256; it is never committed here.
#  B  no Marquee card yet -> no "Breaking Bad" on the Projectivy home screen
#  P1 one Marquee card (Breaking Bad S1E1 at 2:00) -> Marquee is listed among Projectivy channels
#  P2 that card shows on the Projectivy home screen ("Breaking Bad")
# Saves a screenshot and a UI dump of each step to screens/ (first runs also learn the Projectivy UI).
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
LP=com.spocky.projengmenu
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
APK_URL=https://github.com/spocky/miproja1/releases/download/4.74/ProjectivyLauncher-4.74-c101-xda-release.apk
APK_SHA=754b13d8ed9cf12d1b42c99c0e79c41a61e4516ec36d0710ce3d8f6283e509fc
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
curl -sSL -o "$WORK/p.apk" "$APK_URL"
echo "$APK_SHA  $WORK/p.apk" | sha256sum -c - || { echo "FAIL: launcher APK checksum"; exit 1; }
AS=$(ls -d ${ANDROID_HOME:-/usr/local/lib/android/sdk}/build-tools/*/ 2>/dev/null | tail -1)apksigner
[ -x "$AS" ] && "$AS" verify --print-certs "$WORK/p.apk" | grep -E 'DN|SHA-256' | head -3
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=200 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
URL="http://10.0.2.2:8096/test.mp4"
$A install -r "$WORK/p.apk" | tail -1
for p in android.permission.READ_TV_LISTINGS com.android.providers.tv.permission.READ_EPG_DATA; do $A shell pm grant $LP $p 2>/dev/null && echo "granted $p"; done
echo "setup $(( $(date +%s) - T0 )) s"
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
snap() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml > "$OUT/$1.xml" 2>/dev/null; $A exec-out screencap -p > "$OUT/$1.png"; }
pk() { grep -o 'package="[^"]*"' "$OUT/$1.xml" | sort | uniq -c | sort -rn | head -2 | tr '\n' ' '; }
texts() { tr '>' '\n' < "$OUT/$1.xml" | grep -oE '(text|content-desc)="[^"]+"' | sed 's/^[a-z-]*="//;s/"$//' | sort -u | tr '\n' '|'; }
launcher() { $A shell am start -n $LP/.ui.home.MainActivity >/dev/null 2>&1; sleep "${1:-5}"; }
key() { $A shell input keyevent "$@"; sleep 0.6; }

# first run: tap through the welcome pages and permission prompts, then make Projectivy the home screen
tap() { # tap the centre of the first node whose text is one of $1 (regex)
  local b; b=$(tr '>' '\n' < "$OUT/$2.xml" | grep -E "(text|content-desc)=\"($1)\"" | grep -o 'bounds="[^"]*"' | head -1 | tr -dc '0-9,[]' | tr '[]' '  ')
  [ -n "$b" ] || return 1
  set -- $(echo $b | tr ',' ' '); $A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); sleep 1.2; return 0; }
launcher 4
for i in $(seq 1 12); do
  snap "0-first-$i"; echo "first $i [$(pk 0-first-$i)]: $(texts 0-first-$i | cut -c1-200)"
  # optional extras are declined (No), so the wizard never leaves for Android Settings
  grep -q 'package=' "$OUT/0-first-$i.xml" || { key 4; continue; }
  grep -q "package=\"$LP\"" "$OUT/0-first-$i.xml" || { echo "left Projectivy: $(pk 0-first-$i)"; key 4; continue; }
  tap 'No|NO|Not now|Later|No thanks|Skip|SKIP' "0-first-$i" || tap 'Next|NEXT|Allow|ALLOW|While using the app|OK|Ok|Done|DONE|Finish|Continue|Got it|Start|Always|ALWAYS|Accept|I agree|Close|GET STARTED|Get started|Get Started' "0-first-$i" || break
done
HOMEA=$($A shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | grep -o "$LP/[^ ]*" | head -1 | tr -d '\r')
echo "home activity: $HOMEA"; [ -n "$HOMEA" ] && $A shell cmd package set-home-activity "$HOMEA"
# B
launcher 3; snap 1-before; echo "before [$(pk 1-before)]"
if ! grep -q "$LP" "$OUT/1-before.xml"; then res B 0 "Projectivy home not on screen: $(texts 1-before | cut -c1-200)"; elif grep -q "Welcome!" "$OUT/1-before.xml"; then res B 0 "still on the welcome pages"; elif grep -q 'Breaking Bad' "$OUT/1-before.xml"; then res B 0 "Breaking Bad already shown"; else res B 1 "no Breaking Bad: $(texts 1-before | cut -c1-300)"; fi

# a Marquee card
$A logcat -c
$A shell am start -n $HOME_ACT --es testPlay "$URL" --ei testEp 1 --el testFrom 120000 >/dev/null
for _ in $(seq 1 30); do $A logcat -d -s MarqueeWatchNext:I | grep -q 'CONTINUE tt0903747:1:1' && break; sleep 0.5; done
echo "card: $($A logcat -d -s MarqueeWatchNext:I | grep ' rows:' | tail -1 | sed 's/.*rows: *//')"
key 4; sleep 1; $A shell am force-stop $PKG

# P2: the home screen after the card
launcher 4; snap 2-after; echo "after [$(pk 2-after)]: $(texts 2-after | cut -c1-300)"
for i in 1 2 3; do key 20; done; snap 2b-after-down
if ! grep -q "package=\"$LP\"" "$OUT/2-after.xml"; then res P2 0 "Projectivy not on screen: $(pk 2-after)"; elif grep -q 'Breaking Bad' "$OUT/2-after.xml" "$OUT/2b-after-down.xml"; then res P2 1 "Breaking Bad card shown"; else res P2 0 "$(texts 2-after | cut -c1-300) / $(texts 2b-after-down | cut -c1-300)"; fi

# P1: Projectivy channel settings list Marquee (menu key opens the launcher settings)
key 82; snap 3-menu; echo "menu: $(texts 3-menu | cut -c1-400)"
if grep -qi 'Marquee' "$OUT/3-menu.xml" "$OUT/2-after.xml" "$OUT/2b-after-down.xml"; then res P1 1 "Marquee named on screen"; else res P1 0 "Marquee not named on screen (see 3-menu.png)"; fi

# the key screens as small JPEGs in the log (artifact storage is not reachable from every reviewer)
for n in 1-before 2-after 2b-after-down 3-menu; do
  [ -s "$OUT/$n.png" ] || continue
  ffmpeg -loglevel error -y -i "$OUT/$n.png" -vf scale=960:-2 -q:v 6 "$WORK/$n.jpg" && base64 < "$WORK/$n.jpg" | tr -d "\n" | fold -w 3000 | sed "s/^/IMG $n /"
done
echo "test took $(( $(date +%s) - T1 )) s (setup $(( T1 - T0 )) s)" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
