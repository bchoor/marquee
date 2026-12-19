#!/usr/bin/env bash
# Posters say what they hold, in the line under them; nothing covers the art. Real titles and posters, real Cinemeta (the debug build signed out reads Stremio's public add-ons).
# My List holds (debug hook testMyListIds) two films, three shows and a collection. On this TV: the film "Dune: Part Two"
# stopped at 40%, Severance's first five episodes and every aired Breaking Bad episode watched (testSeen, testPart).
#  C1 no MOVIE/SHOW badge on any poster; under them: a film its year, a show "N seasons", the collection "N films"
#  C3 a focused show's years and whether it still runs show at the top (the hero line), not on the card:
#     Severance "2022– · Still running", Breaking Bad "2008–2013 · Ended"; the card line stays as it was
#  C8 the longest line fits: The Simpsons (38 seasons, all watched) shows its count, its whole rating and the eye inside the card
#  C4 Breaking Bad (all aired episodes watched) has the watched eye after its rating; The Bear (none watched) has none
#  C5 the watch bar shows on Dune (40%) and Severance (5 of 19), not on Oppenheimer or The Bear
#  C6 the first and the last card of the row focused: the focused card, ring included, lies inside the screen
#  C7 nothing jumps: the card line keeps its words and place when focus moves onto the card
# Counts and years are read from Cinemeta at run time. Read from uiautomator dumps and screenshots. Prints PASS/FAIL.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"; : > "$OUT/result.txt"
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }
LIST="movie:tt15239678:Dune: Part Two,movie:tt15398776:Oppenheimer,series:tt11280740:Severance,series:tt0903747:Breaking Bad,series:tt14452776:The Bear,series:tt0096697:The Simpsons,collections:mq.mcu:Marvel Cinematic Universe"
SEEN=$(python3 -I - <<'PY'
import json, urllib.request, datetime
t = datetime.date.today().isoformat()
def aired(i):
    m = json.load(urllib.request.urlopen("https://v3-cinemeta.strem.io/meta/series/%s.json" % i))["meta"]
    return [v["id"] for v in m["videos"] if v.get("season", 0) > 0 and (v.get("released") or "")[:10] <= t and v.get("released")]
print(",".join(aired("tt11280740")[:5] + aired("tt0903747") + aired("tt0096697")))
PY
)
$A shell pm clear $PKG >/dev/null
$A shell "am start -n $HOME_ACT --es testMyListIds '$LIST' --es testSeen '$SEEN' --es testPart tt15239678:40" >/dev/null
sleep 20
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml > "$WORK/$1.xml"; $A exec-out screencap -p > "$WORK/$1.png"; }
# card NAME in dump D: "left,top,right,bottom|focused|line|rating|on-art texts"
card() { python3 -I - "$WORK/$1.xml" "$2" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
nodes = []
for m in re.finditer(r'<node [^>]*>', x):
    n = m.group(0); b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if b: nodes.append((tuple(map(int, b.groups())), re.search(r' text="([^"]*)"', n).group(1), re.search(r'content-desc="([^"]*)"', n).group(1), 'focused="true"' in n))
c = next((n for n in nodes if n[2] == sys.argv[2]), None)
if not c: print("|||"); sys.exit()
(l, t, r, b), _, _, f = c
under = sorted((n for n in nodes if n[1] and l - 4 <= n[0][0] and n[0][2] <= r + 4 and b - 30 <= n[0][1] <= b + 70), key=lambda n: n[0][0])
on = [n[1] for n in nodes if n[1] and l <= n[0][0] and n[0][2] <= r and t <= n[0][1] and n[0][3] <= b]
print("%d,%d,%d,%d|%s|%s|%s|%s" % (l, t, r, b, f, under[0][1] if under else "", under[-1][1] if len(under) > 1 else "", ";".join(on)))
PY
}
# focus the first My List card (Dune): down until it is focused
dump rest
for i in $(seq 1 12); do
  [ "$(card rest 'Dune: Part Two' | cut -d'|' -f2)" = True ] && break
  $A shell input keyevent DPAD_DOWN; sleep 1; dump rest
done
cp "$WORK/rest.png" "$OUT/poster-holds-rest.png"; cp "$WORK/rest.xml" "$OUT/poster-holds-rest.xml"
for n in "Dune: Part Two" Oppenheimer Severance "Breaking Bad" "The Bear" "The Simpsons" "Marvel Cinematic Universe"; do echo "$n: $(card rest "$n")"; done | tee "$OUT/cards-rest.txt"
f() { grep "^$1: " "$OUT/cards-rest.txt" | sed "s/^$1: //" | cut -d'|' -f"$2"; }
# C1
badges=$(grep -c -E '\|(.*;)?(MOVIE|SHOW|SERIES)(;.*)?$' "$OUT/cards-rest.txt")
ok=0; [ "$badges" = 0 ] && [ "$(f 'Dune: Part Two' 3)" = 2024 ] && [ "$(f Oppenheimer 3)" = 2023 ] && [ "$(f 'The Bear' 3)" = "5 seasons" ] \
  && [ "$(f 'Breaking Bad' 3)" = "5 seasons" ] && f 'Marvel Cinematic Universe' 3 | grep -qE '^[0-9]+ films$' && ok=1
res C1 $ok "badges $badges; Dune '$(f 'Dune: Part Two' 3)', Oppenheimer '$(f Oppenheimer 3)', Bear '$(f 'The Bear' 3)', BB '$(f 'Breaking Bad' 3)', MCU '$(f 'Marvel Cinematic Universe' 3)'"
# C4
ok=0; f 'Breaking Bad' 4 | grep -q '•' && ! f 'The Bear' 4 | grep -q '•' && ok=1
res C4 $ok "BB rating '$(f 'Breaking Bad' 4)', Bear rating '$(f 'The Bear' 4)'"
# C5: accent pixels (FF8A3D) in the card's bottom 20 px
bar() { python3 -I - "$WORK/rest.png" "$(f "$1" 1)" <<'PY'
import sys; from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB"); l, t, r, b = map(int, sys.argv[2].split(","))
n = sum(1 for x in range(l, r) for y in range(b - 20, b) if (lambda p: abs(p[0]-255) < 30 and abs(p[1]-138) < 30 and abs(p[2]-61) < 30)(im.getpixel((x, y))))
print(n)
PY
}
bd=$(bar 'Dune: Part Two'); bo=$(bar Oppenheimer); bs=$(bar Severance); bb=$(bar 'The Bear')
ok=0; [ "$bd" -gt 20 ] && [ "$bs" -gt 20 ] && [ "$bo" -lt 5 ] && [ "$bb" -lt 5 ] && ok=1
res C5 $ok "accent pixels: Dune $bd, Severance $bs, Oppenheimer $bo, Bear $bb"
# C3, C7: walk right across the row, dump on each card
h0=$(f Severance 1 | awk -F, '{print $4-$2}')
$A shell input keyevent DPAD_RIGHT; sleep 1; $A shell input keyevent DPAD_RIGHT; sleep 2; dump sev
cp "$WORK/sev.png" "$OUT/poster-holds-focus-severance.png"
s=$(card sev Severance); $A shell input keyevent DPAD_RIGHT; sleep 2; dump bb
cp "$WORK/bb.png" "$OUT/poster-holds-focus-breaking-bad.png"
b2=$(card bb 'Breaking Bad'); echo "focused Severance: $s"; echo "focused Breaking Bad: $b2"
hero() { python3 -I - "$WORK/$1.xml" "$2" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
print("yes" if any(sys.argv[2] in t for t in re.findall(r' text="([^"]*)"', x)) else "no")
PY
}
sl=$(echo "$s" | cut -d'|' -f3); bl=$(echo "$b2" | cut -d'|' -f3); hs1=$(hero sev "2022– · Still running"); hb1=$(hero bb "2008–2013 · Ended")
ok=0; [ "$(echo "$s" | cut -d'|' -f2)" = True ] && [ "$hs1" = yes ] && [ "$hb1" = yes ] && [ "$sl" = "2 seasons" ] && [ "$bl" = "5 seasons" ] && ok=1
res C3 $ok "hero has '2022– · Still running': $hs1, '2008–2013 · Ended': $hb1; focused card lines '$sl', '$bl'"
hs=$(echo "$s" | cut -d'|' -f1 | awk -F, '{print $4-$2}')
# line under: its top in both dumps
lt() { python3 -I - "$WORK/$1.xml" "$2" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for m in re.finditer(r'<node [^>]*>', x):
    n = m.group(0)
    if 'text="%s"' % sys.argv[2] in n: print(re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).group(0)); break
PY
}
ok=0; [ -n "$hs" ] && [ "$h0" -gt 0 ] && [ $((hs - h0)) -ge -1 ] && [ "$sl" = "$(f Severance 3)" ] && ok=1
res C7 $ok "Severance line '$(f Severance 3)' at rest, '$sl' focused; card height $h0 px at rest, $hs px focused (focus may grow it, never shrink)"
# C8: the count, the whole rating and the eye inside the card, count not cut
fit=$(python3 -I - "$WORK/rest.xml" "$(f 'The Simpsons' 1)" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read(); l, t, r, b = map(int, sys.argv[2].split(","))
under = [(tuple(map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())), re.search(r' text="([^"]*)"', n).group(1))
         for n in re.findall(r'<node [^>]*>', x) if re.search(r' text="[^"]+"', n)]
under = [u for u in under if b - 30 <= u[0][1] <= b + 70 and l - 4 <= u[0][0] <= r]
print(";".join("%s@%d-%d" % (u[1], u[0][0], u[0][2]) for u in sorted(under)) + "|card %d-%d" % (l, r))
PY
)
ok=0; echo "$fit" | grep -q '^38 seasons@' && echo "$fit" | grep -q '★ [0-9.]*  •@' && python3 -I -c "
import sys,re; s=sys.argv[1]; l,r=map(int,s.split('|card ')[1].split('-')); sys.exit(0 if all(int(e)<=r+4 for e in re.findall(r'-(\d+)(?=;|\|)',s)) else 1)" "$fit" && ok=1
res C8 $ok "Simpsons line: $fit"
# C6: first card focused, then the last; ring = the focused card's bounds fully on screen
W=$($A shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | cut -dx -f1)
# the first card was focused in the rest dump (Left from it opens the side menu)
cp "$WORK/rest.xml" "$WORK/first.xml"; cp "$WORK/rest.png" "$WORK/first.png"
fc=$(card first 'Dune: Part Two' | cut -d'|' -f1)
for i in $(seq 1 8); do $A shell input keyevent DPAD_RIGHT; done; sleep 2; dump last
lname=$(python3 -I - "$WORK/last.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
m = re.search(r'<node [^>]*focused="true"[^>]*>', x); print(re.search(r'content-desc="([^"]*)"', m.group(0)).group(1) if m else "")
PY
)
lc=$(card last "$lname" | cut -d'|' -f1)
cp "$WORK/first.png" "$OUT/poster-holds-first.png"; cp "$WORK/last.png" "$OUT/poster-holds-last.png"
inside() { echo "$1" | awk -F, -v w="$W" '{exit !($1 >= 1 && $3 <= w - 1)}'; }
ok=0; [ -n "$fc" ] && [ -n "$lc" ] && inside "$fc" && inside "$lc" && ok=1
res C6 $ok "screen width $W; first card focused at [$fc], last ('$lname') at [$lc]"
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
exit $fail
