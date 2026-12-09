#!/usr/bin/env bash
# The remote mic opens Marquee Search while Marquee is in front (Bikram, 2026-12-03), the agreed checks, under 2 minutes.
#  C1 the APK: SearchActivity takes android.intent.action.SEARCH and carries android.app.searchable (res/xml/searchable.xml)
#  C2 on Home, an ACTION_SEARCH with query "batman" (what the system sends for spoken words) opens Search with batman in the box
#  C3 on Home, the remote Search key opens Search
#  C4 with Search open, a second ACTION_SEARCH ("dune") replaces the words on the same screen: one Search in the task
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
WORK=$(mktemp -d)
mkdir -p "$OUT"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeVoice:D MarqueeSplash:D 2>/dev/null; }
waitlog() { local n=0; while [ $n -lt $(( $2 * 5 )) ]; do log | grep -q "$1" && return 0; sleep 0.2; n=$((n + 1)); done; return 1; }
top() { $A shell dumpsys activity activities 2>/dev/null | grep -m1 -E "topResumedActivity|mResumedActivity" | sed 's/.*\///; s/[ }].*//'; }
# distinct SearchActivity records (dumpsys names each record on several lines, so count unique ids)
searches() { $A shell dumpsys activity activities 2>/dev/null | grep -o "ActivityRecord{[0-9a-f]* u0 $PKG/[A-Za-z0-9.]*SearchActivity" | sort -u | wc -l | tr -d ' '; }
boxtext() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"
  python3 - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
m = re.search(r'<node [^>]*resource-id="android:id/search_src_text"[^>]*>', x)
print(re.search(r' text="([^"]*)"', m.group(0)).group(1) if m else "")
PY
}
shot() { $A exec-out screencap -p > "$OUT/mic-$1.png"; }
home() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT >/dev/null; waitlog "reveal t=" 9; sleep 1.5; }

# --- C1: the manifest in the APK that was installed
AAPT=$(ls ${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}/build-tools/*/aapt2 2>/dev/null | tail -1)
if [ -n "$AAPT" ] && [ -f "$APK" ]; then
  "$AAPT" dump xmltree --file AndroidManifest.xml "$APK" > "$WORK/m.txt" 2>/dev/null
  awk '/E: activity/{a=0} /SearchActivity/{a=1} a' "$WORK/m.txt" > "$WORK/s.txt"
  grep -q 'android.intent.action.SEARCH' "$WORK/s.txt" && grep -q 'android.app.searchable' "$WORK/s.txt" && c1=1 || c1=0
  "$AAPT" dump xmltree --file res/xml/searchable.xml "$APK" > "$WORK/x.txt" 2>/dev/null || "$AAPT" dump resources "$APK" | grep -q searchable
  cp "$WORK/s.txt" "$OUT/mic-c1-manifest.txt"
  res C1 $c1 "SearchActivity block: $(grep -o 'android.intent.action.SEARCH\|android.app.searchable' "$WORK/s.txt" | tr '\n' ' ')"
else
  res C1 0 "no aapt2 or APK to read ($AAPT, $APK)"
fi
q=$($A shell cmd package query-activities -a android.intent.action.SEARCH $PKG 2>/dev/null | grep -c SearchActivity)
echo "query-activities SEARCH -> SearchActivity entries: $q"

# --- C2: spoken words arrive as ACTION_SEARCH while Home is in front
home
$A shell am start -a android.intent.action.SEARCH -p $PKG --es query batman >/dev/null
waitlog "search intent" 5; sleep 3
t=$(top); b=$(boxtext); shot c2
[ "$t" = "dev.icaruslab.marquee.marquee.SearchActivity" ] && [ "$b" = batman ] && log | grep -q "search intent (6 chars)" && ok=1 || ok=0
res C2 $ok "in front: ${t:-?}, box: '${b}'"

# --- C4: spoken again while Search is open
$A shell am start -a android.intent.action.SEARCH -p $PKG --es query dune >/dev/null
sleep 3
b=$(boxtext); n=$(searches); shot c4
[ "$b" = dune ] && [ "$n" = 1 ] && ok=1 || ok=0
res C4 $ok "box: '${b}', Search screens in the task: $n"

# --- C3: the remote Search key on Home
home
$A shell input keyevent KEYCODE_SEARCH
sleep 2.5
t=$(top); shot c3
[ "$t" = "dev.icaruslab.marquee.marquee.SearchActivity" ] && log | grep -q "search key on HomeActivity" && ok=1 || ok=0
res C3 $ok "in front: ${t:-?}"
log | grep MarqueeVoice
exit $fail
