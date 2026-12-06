#!/usr/bin/env bash
# Search: focus, searching cue and Trakt person ids (marquee PR, Bikram 2026-12-06), checks C2, C3, C5-C9 of
# /mnt/project-files/search-focus/criteria.md. C1 is tools/screens/search-down-proof.sh. Under 2 minutes.
# Stand-ins: the debug build's preview add-ons and TMDB sample (people answer 6 s late: testPeopleMs), and
# tools/screens/trakt-standin.py for Trakt's /people calls.
set -u
OUT=${OUT:-search-cue}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
P=com.bchoor.marquee
HOME_ACT=$P/com.notdxbi.dxbi.tv.marquee.HomeActivity
S=$P/com.notdxbi.dxbi.tv.marquee.SearchActivity
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
mkdir -p "$OUT"; : > "$OUT/result.txt"
t0=$(date +%s)
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml > "$OUT/$1.xml" 2>/dev/null; }
has() { grep -q -- "$2" "$OUT/$1.xml"; }
focused() { python3 - "$OUT/$1.xml" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
m = next((n for n in re.findall(r'<node [^>]*>', x) if ' focused="true"' in n), "")
rid = re.search(r'resource-id="([^"]*)"', m); d = re.search(r'content-desc="([^"]*)"', m)
print((rid.group(1) if rid else "") + "|" + (d.group(1) if d else ""))
PY
}
ask() { $A shell am start -a android.intent.action.SEARCH -n $S --es query "'$1'" >/dev/null 2>&1; }
shownlog() { $A logcat -d -s Marquee | grep "search \"$1\": shown=" | tail -1; }
waitshown() { for _ in $(seq 1 60); do [ -n "$(shownlog "$1")" ] && return 0; sleep 0.25; done; return 1; }

python3 tools/screens/trakt-standin.py trakt 18300 "$OUT/trakt.log" & TP=$!
trap 'kill $TP 2>/dev/null' EXIT

[ -f "$APK" ] && $A install -r "$APK" >/dev/null
$A shell settings put global window_animation_scale 0
$A shell am force-stop $P
$A shell am start -n $HOME_ACT --ei testPeopleMs 6000 --ez testTmdbSample true --es testTrakt http://10.0.2.2:18300 --es testTraktId cid-test --es testTraktSecret sec-test >/dev/null
sleep 8

# --- C3: Down with no results yet stays on the box
ask qqxjzvkw; $A shell input keyevent 20; sleep 1; dump c3
f=$(focused c3); [[ "$f" == *search_src_text* ]] && c=1 || c=0; res C3 $c "focus after Down with 0 rows: $f"
waitshown qqxjzvkw

# --- C5, C6, C8, C9: "dun" (titles fast, people 6 s late)
$A logcat -c
# the rows as Search holds them (MarqueeRows), below the fold too: a dump only holds the rows on screen
rowslog() { $A logcat -d -s MarqueeRows | grep "search \"dun\" rows:"; }
ask dun; sleep 3; dump c5a
rowslog > "$OUT/c5a-rows.txt"; tail -1 "$OUT/c5a-rows.txt" | grep -q "searching people" && a=1 || a=0
grep -o 'text="Searching [0-9]* of [0-9]*"' "$OUT/c5a.xml" | head -1 > "$OUT/c6a.txt"; [ -s "$OUT/c6a.txt" ] && b=1 || b=0
waitshown dun; sleep 1; dump c5b
rowslog > "$OUT/c5b-rows.txt"; last=$(tail -1 "$OUT/c5b-rows.txt")
[[ "$last" != *"searching people"* && "$last" == *"Zendaya · Starring"* ]] && a2=1 || a2=0
res C5 $((a && a2)) "at +3 s: $(tail -1 "$OUT/c5a-rows.txt" | sed 's/.*rows: //'); at end: $(echo "$last" | sed 's/.*rows: //')"
grep -oE 'text="[0-9]+ results?"' "$OUT/c5b.xml" | head -1 > "$OUT/c6b.txt"; [ -s "$OUT/c6b.txt" ] && b2=1 || b2=0
res C6 $((b && b2)) "while out: $(cat "$OUT/c6a.txt"); at end: $(cat "$OUT/c6b.txt")"
$A logcat -d -s MarqueeCalls > "$OUT/calls.txt"
idpath=$(grep -cE 'tmdb /search/person|tmdb /person/[0-9]+/(external_ids|combined_credits)|trakt /people/' "$OUT/calls.txt")
pertitle=$(grep -cE 'tmdb /(movie|tv)/[0-9]+/external_ids' "$OUT/calls.txt")
credit=$(grep -cE 'tmdb /credit/' "$OUT/calls.txt")
[ "$idpath" -le 5 ] && [ "$pertitle" = 0 ] && c=1 || c=0
res C8 $c "id path calls=$idpath (≤5), per-title external_ids=$pertitle (0); Appearances /credit calls=$credit (reported)"
shownlog dun | sed 's/^.*search/search/' > "$OUT/c9.txt"
grep -q "Zendaya · Starring" "$OUT/c9.txt" && grep -q "Zendaya · Supporting" "$OUT/c9.txt" && c=1 || c=0
res C9 $c "$(cat "$OUT/c9.txt")"

# --- C7, C2: a new search over old rows (dune -> batman), people still out
ask dune; waitshown dune; sleep 1
$A logcat -c
ask batman; sleep 3; dump c7
has c7 'content-desc="[^"]*Batman' && ! has c7 'content-desc="Dune: Part Two"' && c=1 || c=0
res C7 $c "at +3 s (people still out): Batman cards shown, old Dune rows gone"
$A shell input keyevent 20; sleep 1; dump c2
f=$(focused c2); [[ "$f" == *Batman* ]] && c=1 || c=0; res C2 $c "focus after one Down: $f"

# leave the TV's TMDB and people timing as they were
$A shell am start -n $HOME_ACT --ei testPeopleMs 0 --ez testTmdbSample false >/dev/null
echo "test_s=$(( $(date +%s) - t0 ))" | tee -a "$OUT/result.txt"
