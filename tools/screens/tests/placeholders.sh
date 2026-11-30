#!/usr/bin/env bash
# Rows in their final order from the first frame, filled in place (Bikram, 2026-11-30: My List showed first, then
# Continue watching popped in above it and the remote jumped). Four agreed checks, under 2 minutes. The library
# answers 5 s late (debug hook testSlowMs), so each page is read while loading (about 2 s) and once loaded (about 12 s).
#  C1 Home: the rows on screen while loading are the loaded rows, in the same order
#  C2 Home: row 0 (Continue watching) holds placeholder cards while loading, its titles once loaded
#  C3 Home: with no key pressed, the remote is in row 0 while loading and once loaded
#  C4 Shows: Continue watching is row 0 while loading and once loaded (My List never above it)
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=10 -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$WORK/test.mp4"
ffmpeg -loglevel error -f lavfi -i color=c=orange:size=200x100 -frames:v 1 "$WORK/logo.png"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
# the placeholders pulse forever: with animator time off a dump never waits for the screen to go still
$A shell settings put global animator_duration_scale 0
trap 'kill $SERVER 2>/dev/null; $A shell settings put global animator_duration_scale 1' EXIT
BASE="http://10.0.2.2:8096"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/$1.xml"; cp "$WORK/$1.xml" "$OUT/placeholders-$1.xml"; }
# the page's rows top to bottom, one per line: "title|card,card,...|focused card" (a row = a title over a row of cards)
rows() { python3 - "$WORK/$1.xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
try: root = ET.parse(sys.argv[1]).getroot()
except Exception: sys.exit(0)
RV = "androidx.recyclerview.widget.RecyclerView"
def desc(n): return [c for c in n.iter("node")]
for rv in root.iter("node"):
    kids = list(rv)
    if rv.get("class") != RV or not kids: continue
    def is_row(k):
        c = list(k)
        return len(c) >= 2 and c[0].get("class") == "android.widget.TextView" and c[1].get("class") == RV
    if not any(is_row(k) for k in kids): continue
    for k in [k for k in kids if is_row(k)]:
        c = list(k)
        title = re.sub(r"\s+\d+$", "", c[0].get("text", "")).strip()
        cards = [n for n in c[1] ]
        names, focused = [], ""
        for card in cards:
            d = next((x.get("content-desc") for x in card.iter("node") if x.get("content-desc")), "")
            names.append(d)
            if any(x.get("focused") == "true" for x in card.iter("node")): focused = d
        print(title + "|" + ",".join(names) + "|" + focused)
    break
PY
}
titles() { echo "$1" | cut -d'|' -f1 | tr '\n' ';'; }
# when a dump shows no rows: how big it was and the words on it, so the run says why
why() { [ -n "$2" ] || echo "  ($1: $(wc -c < "$WORK/$1.xml") bytes; text: $(grep -o ' text="[^"]\+"' "$WORK/$1.xml" | head -12 | tr '\n' ' '))"; }
cold() { $A shell am force-stop $PKG; sleep 1; $A shell am start -n $HOME_ACT "$@" >/dev/null; }

# first opening, not timed: seeds Continue watching, My List and three channels, loads every row, keeps each page's layout
cold --ez testLibrary true --es testLive "$BASE" --ei testSlowMs 0; sleep 14
$A logcat -d -s MarqueePlan:I | grep MarqueePlan | sed 's/.*MarqueePlan: //'
T1=$(date +%s)

# Home with the library 5 s late
cold --ei testSlowMs 5000; sleep 2; dump h1; H1=$(rows h1)
sleep 10; dump h2; H2=$(rows h2)
echo "loading:"; echo "$H1"; why h1 "$H1"; echo "loaded:"; echo "$H2"; why h2 "$H2"
[ -n "$H1" ] && [ "$(titles "$H1")" = "$(titles "$H2")" ] && ok=1 || ok=0
res C1 $ok "loading: $(titles "$H1") / loaded: $(titles "$H2")"
r1=$(echo "$H1" | head -1); r2=$(echo "$H2" | head -1)
case "$r1" in "Continue watching|Loading"*) case "$r2" in "Continue watching|Breaking Bad"*) ok=1;; *) ok=0;; esac;; *) ok=0;; esac
res C2 $ok "row 0 loading: '$r1' / loaded: '$r2'"
f1=$(echo "$r1" | cut -d'|' -f3); f2=$(echo "$r2" | cut -d'|' -f3)
[ -n "$f1" ] && [ -n "$f2" ] && ok=1 || ok=0
res C3 $ok "focus in row 0 loading: '$f1' / loaded: '$f2' (elsewhere: $(echo "$H1$H2" | awk -F'|' '$3!=""{print $1": "$3}' | tr '\n' ';'))"
$A exec-out screencap -p > "$OUT/placeholders-home.png"

# Shows with the library 5 s late
cold --es page shows --ei testSlowMs 5000; sleep 2; dump s1; S1=$(rows s1)
sleep 10; dump s2; S2=$(rows s2)
echo "shows loading:"; echo "$S1"; why s1 "$S1"; echo "shows loaded:"; echo "$S2"; why s2 "$S2"
[ "$(echo "$S1" | head -1 | cut -d'|' -f1)" = "Continue watching" ] && [ "$(echo "$S2" | head -1 | cut -d'|' -f1)" = "Continue watching" ] && ok=1 || ok=0
res C4 $ok "row 0 loading: '$(echo "$S1" | head -1 | cut -d'|' -f1)' / loaded: '$(echo "$S2" | head -1 | cut -d'|' -f1)'; rows loading: $(titles "$S1")"

echo "test took $(( $(date +%s) - T1 )) s (setup $(( T1 - T0 )) s)" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
