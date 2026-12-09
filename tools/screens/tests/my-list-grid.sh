#!/usr/bin/env bash
# My List page as Movies and TV Shows grids (criteria: marquee/my-list-grid/criteria.md). No stand-in server:
# the debug hook testMyList seeds the signed-out preview library ("films,shows": Film 1.., Show 1..).
#  C1  My List page rows: Movies (films only), then TV Shows (shows only); no row titled "My List"
#  C2  headings "Movies 9" and "TV Shows 9" on screen; a grid's later lines have no heading
#  C3  every poster of a line is whole on screen (no line wider than the screen); 9 films = lines of 7 + 2
#  C4  Down from Film 1 lands on Film 8 (line 2, first column)
#  C5  Right x7 on line 1 stays on Film 7 (no scroll past the line's end)
#  C6  films only: no TV Shows heading; nothing: the empty-page text
#  C7  Home's My List row is unchanged: one mixed row of all 18
#  C9  the Smooth lists rule on this page: no main-thread message over 16 ms holds mq.bind.same or mq.parse
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-my-list-grid}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeHome:D 2>/dev/null; }
pageline() { log | grep -F "page $1: " | tail -1 | sed "s/.*page $1: //"; }
waitpage() { local until=$(( $(date +%s) + $3 )); while [ "$(date +%s)" -lt "$until" ]; do pageline "$1" | grep -qF -- "$2" && break; sleep 0.3; done; pageline "$1"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }
go() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT --es testMyList "$1" ${2:+--es page $2} >/dev/null; }
focused() { dump "$1"; python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    if 'focused="true"' in n:
        d = re.search(r'content-desc="([^"]*)"', n).group(1)
        if d: print(d); break
PY
}

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null

# --- 9 films + 9 shows, My List page
go 9,9 mylist
p=$(waitpage mylist "TV Shows" 20); sleep 1; p=$(pageline mylist)
echo "page: $p" > "$OUT/page.txt"
want="Movies:Film 1,Film 2,Film 3,Film 4,Film 5,Film 6,Film 7 | Movies 2:Film 8,Film 9 | TV Shows:Show 1,Show 2,Show 3,Show 4,Show 5,Show 6,Show 7 | TV Shows 2:Show 8,Show 9"
res C1 $([ "$p" = "$want" ] && echo 1 || echo 0) "rows: $p"
dump grid
read -r heads hidden lines wide <<<"$(python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
nodes = re.findall(r'<node [^>]*>', x)
texts = [re.search(r' text="([^"]*)"', n).group(1) for n in nodes]
heads = int(any(re.fullmatch(r"Movies\s+9", t) for t in texts))
hidden = int(not any(re.match(r"(Movies|TV Shows) 2", t) for t in texts))
W = int(re.search(r'bounds="\[0,0\]\[(\d+),', x).group(1))
cards = {}
for n in nodes:
    d = re.search(r'content-desc="((Film|Show) \d+)"', n)
    if d:
        b = list(map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups()))
        cards[d.group(1)] = b
films = sorted((v for k, v in cards.items() if k.startswith("Film")), key=lambda b: (b[1], b[0]))
ys = sorted({b[1] for b in films}); per = [sum(1 for b in films if b[1] == y) for y in ys]
whole = int(all(0 <= b[0] and b[2] <= W for b in cards.values()) and len(cards) > 0)
print(heads, hidden, "+".join(map(str, per)) or "none", whole)
PY
)"
res C3 $([ "$wide" = 1 ] && [ "$lines" = "7+2" ] && echo 1 || echo 0) "all posters whole on screen: $wide; film lines on screen: $lines"
f0=$(focused land)
$A shell input keyevent KEYCODE_DPAD_DOWN; sleep 1
f1=$(focused down)
res C4 $([ "$f0" = "Film 1" ] && [ "$f1" = "Film 8" ] && echo 1 || echo 0) "landed on $f0, Down -> $f1"
$A shell input keyevent KEYCODE_DPAD_UP; sleep 1
for i in 1 2 3 4 5 6 7; do $A shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.3; done; sleep 1
f2=$(focused right)
res C5 $([ "$f2" = "Film 7" ] && echo 1 || echo 0) "Right x7 from Film 1 -> $f2"
# TV Shows sits under the Movies grid: Down from Film 1 twice (Film 8, then Show 1) brings it up
for i in 1 2 3 4 5 6; do $A shell input keyevent KEYCODE_DPAD_LEFT; sleep 0.3; done
$A shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.6; $A shell input keyevent KEYCODE_DPAD_DOWN; sleep 1
f3=$(focused shows)
tv=$(grep -o ' text="[^"]*"' "$WORK/u.xml" | grep -cE 'text="TV Shows[[:space:]]+9"')
res C2 $([ "$heads" = 1 ] && [ "$tv" -ge 1 ] && [ "$f3" = "Show 1" ] && [ "$hidden" = 1 ] && echo 1 || echo 0) "heading Movies 9: $heads; Down x2 -> $f3 with heading TV Shows 9 on screen: $tv; later lines without heading: $hidden"
sleep 2
$A logcat -d -s Marquee > "$OUT/smooth.txt"
bad=$(grep "main busy" "$OUT/smooth.txt" | grep -c "mq.bind.same \|mq.parse ")
res C9 $([ "$bad" = 0 ] && echo 1 || echo 0) "main-thread messages over 16 ms holding a redraw of an unchanged card or a parse: $bad (all over 16 ms: $(grep -c 'main busy' "$OUT/smooth.txt"))"

# --- Home: My List row unchanged (Home first shows its last layout as placeholder cards with no names: wait for the real row)
go 9,9
h=$(waitpage home "My List:Film 1" 20); sleep 1; h=$(pageline home)
ml=$(printf '%s' "$h" | tr '|' '\n' | grep '^ *My List:' | sed 's/^ *My List://; s/ *$//')
res C7 $([ "$ml" = "Film 1,Film 2,Film 3,Film 4,Film 5,Film 6,Film 7,Film 8,Film 9,Show 1,Show 2,Show 3,Show 4,Show 5,Show 6,Show 7,Show 8,Show 9" ] && echo 1 || echo 0) "Home My List row: $ml"

# --- films only, then nothing
$A shell pm clear $PKG >/dev/null
go 3,0 mylist
p3=$(waitpage mylist "Movies" 20); sleep 1; p3=$(pageline mylist)
$A shell pm clear $PKG >/dev/null
go 0,0 mylist; sleep 8; dump empty
e=$(grep -c 'My List is empty' "$WORK/u.xml")
res C6 $([ "$p3" = "Movies:Film 1,Film 2,Film 3" ] && [ "$e" -ge 1 ] && echo 1 || echo 0) "films only: $p3; empty page text shown: $e"

echo "test_s=$(( $(date +%s) - T0 ))" | tee -a "$OUT/result.txt"
exit $fail
