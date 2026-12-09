#!/usr/bin/env bash
# Cast member page (Bikram 2026-12-06), checks C1-C8 of /mnt/project-files/cast-profile/criteria.md. Under 2 minutes.
# Stand-ins: the debug build's TMDB sample (testTmdbSample): a film whose cast is Zendaya (9001, actor),
# Stand-in Director (9002, no photo, no story) and Stand-in Actor-Director (9003), with their details and credits.
# The film's Cinemeta page itself comes from the preview add-ons / Cinemeta as on every title check.
set -u
OUT=${OUT:-cast-profile}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=dev.icaruslab.marquee
HOME_ACT=$P/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$P/dev.icaruslab.marquee.marquee.TitleActivity
PERSON=dev.icaruslab.marquee.marquee.PersonActivity
S=$P/dev.icaruslab.marquee.marquee.SearchActivity
FILM="--es id tt15239678 --es type movie --es name Dune:_Part_Two"
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
mkdir -p "$OUT"; : > "$OUT/result.txt"
t0=$(date +%s)
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml > "$OUT/$1.xml" 2>/dev/null; }
has() { grep -q -- "$2" "$OUT/$1.xml"; }
# the resumed activity's own name (the last part of its class), e.g. PersonActivity
top() { $A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -oE '[A-Za-z]+Activity' | tail -1; }
focused() { python3 -I - "$OUT/$1.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
m = next((n for n in re.findall(r'<node [^>]*>', x) if ' focused="true"' in n), "")
d = re.search(r'content-desc="([^"]*)"', m); print(d.group(1) if d else "")
PY
}
# the y (top) of the node whose text starts with $2, or whose content-desc is $2
ytop() { python3 -I - "$OUT/$1.xml" "$2" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    t = re.search(r' text="([^"]*)"', n); d = re.search(r'content-desc="([^"]*)"', n)
    if (t and t.group(1).startswith(sys.argv[2])) or (d and d.group(1) == sys.argv[2]):
        print(re.findall(r'\d+', re.search(r'bounds="([^"]*)"', n).group(1))[1]); break
PY
}
# width and height of the node whose content-desc is $2
size() { python3 -I - "$OUT/$1.xml" "$2" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    d = re.search(r'content-desc="([^"]*)"', n)
    if d and d.group(1) == sys.argv[2]:
        a = list(map(int, re.findall(r'\d+', re.search(r'bounds="([^"]*)"', n).group(1)))); print(a[2]-a[0], a[3]-a[1]); break
PY
}
shownlog() { $A logcat -d -s Marquee | grep "person \"$1\": shown=" | tail -1 | sed 's/^.*shown=//'; }
waitperson() { for _ in $(seq 1 40); do [ -n "$(shownlog "$1")" ] && return 0; sleep 0.25; done; return 1; }
person() { $A shell am start -n $P/$PERSON --ei person_id "$1" --es person_name "'$2'" >/dev/null; }
film() { $A shell am start -n $TITLE_ACT $FILM >/dev/null; }
# from the film page: the remote onto the cast row's face $1 (Down from the buttons, then right)
# the cast row sits under the buttons (often below the screen's edge): Down from the buttons until the remote is on face $1
toface() { for _ in $(seq 1 8); do dump face; [ "$(focused face)" = "$1" ] && return 0
  $A shell input keyevent 20; sleep 0.8; done; dump face; [ "$(focused face)" = "$1" ]; }

[ -f "$APK" ] && $A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0
$A shell am force-stop $P
$A shell am start -n $HOME_ACT --ez testTmdbSample true >/dev/null
sleep 6

# --- C1: OK on a cast face opens the person page, not Search; Back returns to the film
$A logcat -c
film; sleep 5
toface Zendaya && onface=1 || onface=0
$A shell input keyevent 23; sleep 2
a=$(top); $A shell input keyevent 4; sleep 1.5; b=$(top)
[ "$onface" = 1 ] && [ "$a" = PersonActivity ] && [ "$b" = TitleActivity ] && c=1 || c=0
res C1 $c "remote on Zendaya's face=$onface; after OK top=$a; after Back top=$b (show pages: no face row, see criteria note)"

# --- C2, C3, C6, C8: the actor's page
$A logcat -c
person 9001 Zendaya; waitperson Zendaya; sleep 1; dump p1
read w h <<<"$(size p1 portrait)"
[ -n "${w:-}" ] && [ $(( h * 2 )) -ge $(( w * 3 - 6 )) ] && [ $(( h * 2 )) -le $(( w * 3 + 6 )) ] && c=1 || c=0
read w2 h2 <<<"$( person 9002 x; sleep 3; dump p2; size p2 portrait)"
[ "$c" = 1 ] && [ "${w2:-0}" = "$w" ] && [ "${h2:-0}" = "$h" ] && c=1 || c=0
res C2 $c "portrait ${w:-?}x${h:-?} (2:3); no-photo person block ${w2:-?}x${h2:-?} (same size)"
# the page draws the name in capitals (text="ZENDAYA"): matched without case
grep -qi 'text="Zendaya"' "$OUT/p1.xml" && has p1 'Born 1 Sep 1996, Oakland' && has p1 'Stand-in biography' && a=1 || a=0
y1=$(ytop p2 "Starring"); y1=${y1:-$(ytop p2 "Directed by")}
has p2 'Born 30 Jul 1970' && b=1 || b=0
res C3 $((a && b)) "actor: name, facts, story shown=$a; empty-story person: facts=$b, rows start y=${y1:-?} (compared in C6 run)"

$A logcat -c
person 9001 Zendaya; waitperson Zendaya; sleep 1; dump c6a
ya=$(ytop c6a "Stand-in biography"); ra=$(ytop c6a "Starring"); la=$(grep -o 'text="▸ [^"]*"' "$OUT/c6a.xml" | head -1)
$A shell input keyevent 22; sleep 0.8; dump c6b
yb=$(ytop c6b "Stand-in biography"); rb=$(ytop c6b "Starring"); lb=$(grep -o 'text="▸ [^"]*"' "$OUT/c6b.xml" | head -1)
[[ "$la" == *"as Chani"* ]] && [ "$la" != "$lb" ] && [ -n "$lb" ] && [ "$ya" = "$yb" ] && [ "$ra" = "$rb" ] && [ "${y1:-x}" = "$ra" ] && c=1 || c=0
res C6 $c "line before: $la; after ▶: $lb; story y $ya→$yb, rows y $ra→$rb; empty-story rows y ${y1:-?}"
$A logcat -d -s Marquee | grep 'main busy' > "$OUT/mainwatch.txt"
slow=$(grep -c . "$OUT/mainwatch.txt"); work=$(grep -cE 'mq\.parse |mq\.bind\.same ' "$OUT/mainwatch.txt")
res C8 $([ "$slow" = 0 ] && echo 1 || echo 0) "main-thread messages over 16 ms while loading and moving: $slow, of them holding parsing or same-card redraws: $work (MainWatch, $OUT/mainwatch.txt)"

# --- C4: same grouping as Search for the same person
$A logcat -c
person 9001 Zendaya; waitperson Zendaya; pg=$(shownlog Zendaya)
$A shell am start -a android.intent.action.SEARCH -n $S --es query "'zendaya'" >/dev/null
for _ in $(seq 1 60); do sl=$($A logcat -d -s Marquee | grep 'search "zendaya": shown=' | tail -1); [ -n "$sl" ] && break; sleep 0.25; done
sg=$(echo "$sl" | grep -oE 'Zendaya · [A-Za-z ]+:[0-9]+' | sed 's/Zendaya · //' | paste -sd, -)
pgn=$(echo "$pg" | tr -d '[] ' ); sgn=$(echo "$sg" | tr -d ' ')
[ -n "$pgn" ] && [ "$pgn" = "$sgn" ] && c=1 || c=0
res C4 $c "person page rows: $pg; Search rows: $sg"

# --- C5: a director's Directed by first; an actor who directed: after Supporting
$A logcat -c
person 9002 Director; waitperson "Stand-in Director"; d=$(shownlog "Stand-in Director")
person 9003 ActorDirector; waitperson "Stand-in Actor-Director"; e=$(shownlog "Stand-in Actor-Director")
[[ "$d" == "[Directed by:"* ]] && [[ "$e" == *"Supporting:"*"Directed by:"* ]] && c=1 || c=0
res C5 $c "director: $d; actor who directed: $e"

# --- C7: OK on a card opens that title's page
$A logcat -c
person 9001 Zendaya; waitperson Zendaya; sleep 1
dump c7; card=$(focused c7)
$A shell input keyevent 23; sleep 2; t=$(top)
[ -n "$card" ] && [ "$t" = TitleActivity ] && c=1 || c=0
res C7 $c "remote on '$card'; after OK top=$t"

$A shell am start -n $HOME_ACT --ez testTmdbSample false >/dev/null
echo "test_s=$(( $(date +%s) - t0 ))" | tee -a "$OUT/result.txt"
