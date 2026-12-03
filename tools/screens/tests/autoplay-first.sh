#!/usr/bin/env bash
# Autoplay starts on the first add-on that answers with sources (Bikram, 2026-12-02), checks S1 to S4, under 2 minutes.
# Stand-in add-ons (debug hook testAddons): aggsrc answers at once with a 4K DV and a 1080p source, swarmio
# 6 s later with a 4K SDR source; testAddonsEmpty makes aggsrc answer with none. Read from the debug log tag MarqueeOrder.
#  S1 the player is started with aggsrc' source under 1 s after aggsrc answered, before swarmio answers
#  S2 the source played is the first of aggsrc' list (its top-ranked), not swarmio's
#  S4 after play started, swarmio's late source is still added to the sources list
#  S3 aggsrc answers with none: nothing starts until swarmio answers, then its top source plays
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
mkdir -p "$OUT"
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
# "<epoch seconds> <message>" per MarqueeOrder line, provider part of keys stripped
log() { $A logcat -d -v epoch -s MarqueeOrder:I | grep MarqueeOrder | sed -E 's/@[A-Za-z0-9+]*//g; s/^ *([0-9.]+) .*MarqueeOrder *: */\1 /'; }
at() { log | grep -m1 "$1" | cut -d' ' -f1; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
home() { $A shell am start -n $HOME_ACT --ez testAddons true --es testProviders "''" "$@" >/dev/null; sleep 2; }
title() { $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" --ez autoplay true >/dev/null; sleep 7.5; }

# S1, S2, S4: aggsrc answers with sources
stop; home --ez testAddonsEmpty false; $A logcat -c; title
log > "$OUT/s1-log.txt"
ta=$(at 'answered aio'); tp=$(at 'autoplay '); tt=$(at 'answered swarmio')
played=$(log | grep -m1 'autoplay ' | sed 's/^[0-9.]* autoplay \([^ ]*\).*/\1/')
top=$(log | grep -m1 'answered aio' | sed 's/.*listed: \([^ ]*\).*/\1/')
dt=$(awk -v a="$ta" -v p="$tp" 'BEGIN { if (a == "" || p == "") print "none"; else printf "%.2f", p - a }')
before=$(awk -v p="$tp" -v t="$tt" 'BEGIN { print (p != "" && (t == "" || p < t)) ? 1 : 0 }')
ok=$(awk -v d="$dt" 'BEGIN { print (d != "none" && d >= 0 && d < 1) ? 1 : 0 }')
[ "$ok" = 1 ] && [ "$before" = 1 ] && res S1 1 "played $dt s after aggsrc answered, before swarmio" || res S1 0 "dt '$dt', before swarmio '$before'"
case "$played" in aio.2160p.DV.mkv) [ "$played" = "$top" ] && res S2 1 "played $played = aggsrc' top ($top)" || res S2 0 "played $played, top $top";; *) res S2 0 "played '$played', top '$top'";; esac
log | grep -q 'answered swarmio, listed: .*swarmio.2160p.mkv' && res S4 1 "$(log | grep -m1 'answered swarmio' | cut -d' ' -f2-)" || res S4 0 "swarmio's source not listed after play"

# S3: aggsrc answers with none
stop; home --ez testAddonsEmpty true; $A logcat -c; title
log > "$OUT/s3-log.txt"
tp=$(at 'autoplay '); tt=$(at 'answered swarmio')
played=$(log | grep -m1 'autoplay ' | sed 's/^[0-9.]* autoplay \([^ ]*\).*/\1/')
n=$(log | grep -c 'autoplay ')
after=$(awk -v p="$tp" -v t="$tt" 'BEGIN { print (p != "" && t != "" && p >= t) ? 1 : 0 }')
[ "$after" = 1 ] && [ "$played" = swarmio.2160p.mkv ] && [ "$n" = 1 ] && res S3 1 "nothing on aggsrc' empty answer; played $played once, after swarmio answered" || res S3 0 "played '$played' ($n times), after swarmio '$after'"

$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --ez testAddons false --ez testAddonsEmpty false >/dev/null
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
exit $fail
