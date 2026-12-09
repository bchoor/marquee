#!/usr/bin/env bash
# The TV home screen's Continue watching row (Watch Next), five agreed checks (Bikram, 2026-11-29), under 2 minutes.
# Each is read from the debug log line "rows:", which lists Marquee's own Watch Next rows as the provider holds them
# after every change ("TYPE contentId positionMs | ...").
#  C1 Breaking Bad S1E1 played from 2:00 -> one CONTINUE row for S1E1 at 120-140 s
#  C2 that row's own intent started -> the title page plays S1E1 from 120 s or later
#  C3 S1E1 closed past 90% (S1E2 next) -> the show's row is NEXT S1E2 at 0
#  C5 a film with a CONTINUE row, its Watched chip pressed -> no row for it
#  C4 a film with a CONTINUE row played past 90% and closed -> no row for it
# Uses a 200 s test film served from the CI host. Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
ffmpeg -loglevel error -f lavfi -i testsrc=size=320x180:rate=10:duration=200 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 "$WORK/test.mp4"
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
URL="http://10.0.2.2:8096/test.mp4"
echo "film ready in $(( $(date +%s) - T0 )) s"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }
log() { $A logcat -d -s MarqueeWatchNext:D | grep MarqueeWatchNext; }
rows() { log | grep ' rows:' | tail -1 | sed 's/.*rows: *//'; }
has_rows() { local i; for i in $(seq 1 $(( $1 * 2 ))); do log | grep -q ' rows:' && return 0; sleep 0.5; done; return 1; }
# wait N seconds for the last rows line to match a regex
wait_rows() { local i; for i in $(seq 1 $(( $2 * 2 ))); do rows | grep -qE "$1" && return 0; sleep 0.5; done; return 1; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
back() { $A shell input keyevent 4; }
play_ep() { $A shell am start -n $HOME_ACT --es testPlay "$URL" --ei testEp 1 --el testFrom "$1" ${2:+--ez testNext true} >/dev/null; }
play_film() { $A shell am start -n $HOME_ACT --es testMovie "$1" --es testMovieUrl "$URL" --el testFrom "$2" >/dev/null; }
focus_desc() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'focused="true"' | grep -o 'content-desc="[^"]*"' | head -1; }

# the title page's test sources (debug builds)
$A shell am start -n $HOME_ACT --es testSources "http://10.0.2.2:8096" >/dev/null; sleep 2
T1=$(date +%s)

# C1
stop; play_ep 120000
if wait_rows 'CONTINUE tt0903747:1:1 1[23][0-9]{4}( |$)' 15; then res C1 1 "$(rows)"; else res C1 0 "rows='$(rows)'"; fi
INTENT=$(log | grep ' intent ' | tail -1 | sed 's/.* intent //')
back; sleep 1

# C2
stop
$A shell "am start '$INTENT'" >/dev/null
from=""; for _ in $(seq 1 30); do from=$(log | grep -o 'play tt0903747:1:1 from [0-9]*' | tail -1 | awk '{print $4}'); [ -n "$from" ] && break; sleep 0.5; done
top=$($A shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity')
if [ -n "$INTENT" ] && [ -n "$from" ] && [ "$from" -ge 120000 ]; then res C2 1 "played from $from ms; $top"; else res C2 0 "intent='$INTENT' from='$from' $top"; fi
back; sleep 1

# C3
stop; play_ep 185000 next; sleep 6; back
if wait_rows '(^|\| )NEXT tt0903747:1:2 0( |$)' 8 && ! rows | grep -q 'tt0903747:1:1 '; then res C3 1 "$(rows)"; else res C3 0 "rows='$(rows)'"; fi

# C5 (film tt0111161): a CONTINUE row first, then its Watched chip
stop; play_film tt0111161 120000
wait_rows 'CONTINUE tt0111161 ' 15; pre=$(rows); back; sleep 1
$A logcat -c
$A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 4
d=""; for _ in 1 2 3 4 5 6; do d=$(focus_desc); case "$d" in *'"Mark as watched"'*) break;; esac; $A shell input keyevent 22; sleep 0.3; done
$A shell input keyevent 23
if case "$pre" in *'CONTINUE tt0111161 '*) true;; *) false;; esac && has_rows 6 && ! rows | grep -q 'tt0111161 '; then res C5 1 "before: $pre / after: '$(rows)'"; else res C5 0 "before: $pre / focus $d / after: '$(rows)'"; fi

# C4 (film tt0068646): a CONTINUE row first, then played past 90% and closed
stop; play_film tt0068646 120000
wait_rows 'CONTINUE tt0068646 ' 15; pre=$(rows); back; sleep 1
stop; play_film tt0068646 185000; sleep 6; back
if case "$pre" in *'CONTINUE tt0068646 '*) true;; *) false;; esac && has_rows 8 && ! rows | grep -q 'tt0068646 '; then res C4 1 "before: $pre / after: '$(rows)'"; else res C4 0 "before: $pre / after: '$(rows)'"; fi

log > "$OUT/watch-next-log.txt"
echo "test took $(( $(date +%s) - T1 )) s (film $(( T1 - T0 )) s)" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
