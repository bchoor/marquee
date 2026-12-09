#!/usr/bin/env bash
# Sports page (criteria: project file marquee/sports/criteria.md), C1-C7, under 2 minutes, stand-ins only:
# tools/screens/sports-standin.py is a Stremio API whose one add-on is SerioussportSync (its manifest id, catalog
# ids and catalog meta shape), with fixed events, one future event in ufc-recent, an upcoming and a qualifying catalog.
# Read from the debug log tag MarqueeSports ("rows <page>: Row=card,card | ...") and the focused node.
#  C1 the side menu shows Sports; picking it opens the Sports page
#  C2 page 1's folder grid: UFC, F1, Premier League, NBA, NFL, Tennis, More, in that order
#  C3 page 1's Latest grid: past events only (no future, no qualifying), newest first, min(16, 3 lines) cards;
#     Right past a line's last card stays on it (no sideways scroll)
#  C4 OK on UFC: 2026 = UFC 334, UFC Fight Night 294 | 2025 = UFC 322, UFC 313
#  C5 OK on F1: 2026 season = Qatar, Las Vegas | 2025 season = Abu Dhabi (no qualifying)
#  C6 OK on Premier League: Week of Dec 1, 2026 = Tottenham vs Newcastle | Week of Nov 24, 2026 = Liverpool vs
#     Manchester City, Arsenal vs Chelsea (Tuesday-to-Monday weeks)
#  C7 NFL by week, NBA by month, Tennis shows "No Tennis events yet", More = the boxing event
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-sports}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
T0=$(date +%s)
PORT=${PORT:-18500}
python3 -I tools/screens/sports-standin.py $PORT "$WORK/standin.log" & PS=$!
trap 'kill $PS 2>/dev/null' EXIT
API=http://10.0.2.2:$PORT/api
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
log() { $A logcat -d -s MarqueeSports:D 2>/dev/null; }
rowsof() { log | grep -F "rows $1: " | tail -1 | sed "s#.*rows $1: ##"; }
waitrows() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do [ -n "$(rowsof "$1")" ] && break; sleep 0.3; done; rowsof "$1"; }
key() { $A shell input keyevent "$1"; sleep 0.35; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; [ -n "${1:-}" ] && { cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; }; return 0; }
focused() { dump "${1:-}"; python3 -I - "$WORK/u.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
for n in re.findall(r'<node [^>]*>', x):
    if 'focused="true"' in n:
        d = re.search(r'content-desc="([^"]*)"', n)
        if d and d.group(1): print(d.group(1)); break
PY
}
tap() { dump; python3 -I -c '
import sys, re, xml.etree.ElementTree as ET
want = sys.argv[2].lower()
for n in ET.parse(sys.argv[1]).iter("node"):
    if ((n.get("text") or "").lower() == want or (n.get("content-desc") or "").lower() == want) and n.get("bounds"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)' "$WORK/u.xml" "$1" > "$WORK/xy" && $A shell input tap $(cat "$WORK/xy"); local r=$?; sleep 0.6; return $r; }
# merges a grid's later lines ("2026 2") into its first ("2026"): "Head=a,b | Head=c"
grids() { python3 -I -c '
import re, sys
out = []
for part in [p for p in sys.argv[1].split(" | ") if p]:
    t, _, cards = part.partition("=")
    m = re.match(r"^(.*) (\d+)$", t)
    if out and m and m.group(1) == out[-1][0]: out[-1][1].extend(cards.split(",")); continue
    out.append([t, cards.split(",") if cards else []])
print(" | ".join(h + "=" + ",".join(c) for h, c in out))' "$1"; }
# the remote onto the UFC card wherever the page put it: wait for a focused card, Up one line at a time only
# while it is not a folder card (Up from the top line leaves the rows), then Left by its column
tileidx() { python3 -I -c 'import sys; t=["UFC","F1","Premier League","NBA","NFL","Tennis","More"]; print(t.index(sys.argv[1]) % int(sys.argv[2]) if sys.argv[1] in t else -1)' "$1" "$cols"; }
toufc() {
    local on="" n=0
    while [ $n -lt 10 ]; do on=$(focused); [ -n "$on" ] && break; sleep 0.3; n=$((n + 1)); done
    LANDED=$on; n=0
    while [ "$(tileidx "$on")" -lt 0 ] && [ $n -lt 4 ]; do key 19; on=$(focused); n=$((n + 1)); done
    local i; i=$(tileidx "$on"); [ "$i" -ge 0 ] || return 1
    for _ in $(seq 1 "$i"); do key 21; done
    [ "$(focused)" = UFC ]
}
hub() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT --es testStremio $API --es page sports >/dev/null; waitrows sports 15 >/dev/null; sleep 1; }

$A shell settings put global window_animation_scale 0; $A shell settings put global transition_animation_scale 0
$A shell pm clear $PKG >/dev/null

# --- C1: Home, Back opens the side menu, Sports is in it, picking it opens the Sports page
$A logcat -c; $A shell am start -n $HOME_ACT --es testStremio $API >/dev/null; sleep 4
key 4; dump c1-menu
grep -qF 'content-desc="Sports"' "$WORK/u.xml" && inmenu=1 || inmenu=0
tap "Sports" || true
r1=$(waitrows sports 15)
res C1 $([ $inmenu = 1 ] && [ -n "$r1" ] && echo 1 || echo 0) "Sports in menu=$inmenu, page rows='${r1:0:80}'"

# --- C2, C3: page 1
hub; r=$(grids "$(rowsof sports)"); dump c2-hub
tiles=$(echo "$r" | tr '|' '\n' | sed 's/^ *//; s/ *$//' | grep '^Sports=' | sed 's/^Sports=//')
res C2 $([ "$tiles" = "UFC,F1,Premier League,NBA,NFL,Tennis,More" ] && echo 1 || echo 0) "'$tiles'"
latest=$(echo "$r" | tr '|' '\n' | sed 's/^ *//; s/ *$//' | grep '^Latest=' | sed 's/^Latest=//')
cols=$(rowsof sports | tr '|' '\n' | sed 's/^ *//; s/ *$//' | grep '^Sports=' | sed 's/^Sports=//' | tr ',' '\n' | wc -l | tr -d ' ')
[ "${cols:-0}" -gt 0 ] 2>/dev/null || cols=1
order=$(python3 -I - "$latest" "$cols" <<'PY'
import sys
d = {"UFC 334": "2026-11-29", "UFC Fight Night 294": "2026-11-22", "UFC 322": "2025-11-15", "UFC 313": "2025-03-08",
     "Qatar Grand Prix": "2026-11-29", "Las Vegas Grand Prix": "2026-11-22", "Abu Dhabi Grand Prix": "2025-12-07",
     "Arsenal vs Chelsea": "2026-11-28", "Liverpool vs Manchester City": "2026-11-30", "Tottenham vs Newcastle": "2026-12-02",
     "Lakers vs Celtics": "2026-12-01", "Knicks vs Heat": "2026-11-15", "Chiefs vs Bills": "2026-11-29",
     "Eagles vs Cowboys": "2026-11-30", "Packers vs Bears": "2026-11-22", "Boxing: Usyk vs Fury III": "2026-11-28"}
names = [n for n in sys.argv[1].split(",") if n]
want = min(16, int(sys.argv[2] or 0) * 3)
unknown = [n for n in names if n not in d]
days = [d.get(n, "") for n in names]
ok = not unknown and days == sorted(days, reverse=True) and len(names) == want and want > 0
print(("ok" if ok else "bad") + " n=%d want=%d unknown=%s" % (len(names), want, unknown))
PY
)
# Down past the folder lines to Latest's first card, then Right one more than a line holds
tilelines=$(( (7 + cols - 1) / ${cols:-1} ))
toufc || true; echo "landed on '$LANDED'" | tee -a "$OUT/result.txt"
for _ in $(seq 1 $tilelines); do key 20; done
first=$(focused)
for _ in $(seq 1 $(( cols + 1 ))); do key 22; done
last=$(focused c3-line-end)
lineend=$(echo "$latest" | cut -d, -f"$cols")
res C3 $([ "${order%% *}" = ok ] && [ "$first" = "$(echo "$latest" | cut -d, -f1)" ] && [ "$last" = "$lineend" ] && echo 1 || echo 0) "$order; first='$first'; after Right x$((cols + 1))='$last' (line end '$lineend')"

# --- C4-C7: OK on each folder card (Down/Right from UFC to it), its grid page
folder() {  # $1 index in the folder grid, $2 card name, $3 folder key
    hub
    toufc || { echo "not on UFC: landed '$LANDED', now '$(focused)'"; return; }
    local i=$1; for _ in $(seq 1 $(( i / cols ))); do key 20; done; for _ in $(seq 1 $(( i % cols ))); do key 22; done
    local on; on=$(focused)
    [ "$on" = "$2" ] || { echo "focus='$on'"; return; }
    key 23
    waitrows "sports/$3" 8 >/dev/null; sleep 0.5
    dump "c-$3"
    grids "$(rowsof "sports/$3")"
}
r=$(folder 0 UFC ufc)
res C4 $([ "$r" = "2026=UFC 334,UFC Fight Night 294 | 2025=UFC 322,UFC 313" ] && echo 1 || echo 0) "'$r'"
r=$(folder 1 F1 f1)
res C5 $([ "$r" = "2026 season=Qatar Grand Prix,Las Vegas Grand Prix | 2025 season=Abu Dhabi Grand Prix" ] && echo 1 || echo 0) "'$r'"
r=$(folder 2 "Premier League" epl)
res C6 $([ "$r" = "Week of Dec 1, 2026=Tottenham vs Newcastle | Week of Nov 24, 2026=Liverpool vs Manchester City,Arsenal vs Chelsea" ] && echo 1 || echo 0) "'$r'"
nfl=$(folder 4 NFL nfl); nba=$(folder 3 NBA nba)
folder 5 Tennis tennis >/dev/null; grep -qF 'text="No Tennis events yet"' "$WORK/u.xml" && ten=1 || ten=0
more=$(folder 6 More more)
ok7=0
[ "$nfl" = "Week of Nov 24, 2026=Eagles vs Cowboys,Chiefs vs Bills | Week of Nov 17, 2026=Packers vs Bears" ] &&
[ "$nba" = "December 2026=Lakers vs Celtics | November 2026=Knicks vs Heat" ] && [ $ten = 1 ] &&
[ "$more" = "More=Boxing: Usyk vs Fury III" ] && ok7=1
res C7 $ok7 "NFL '$nfl'; NBA '$nba'; Tennis empty text=$ten; More '$more'"

echo "took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
