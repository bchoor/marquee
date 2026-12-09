#!/usr/bin/env bash
# Autoplay starts on the first add-on that answers with sources (Bikram, 2026-12-02), checks S1 to S4, under 2 minutes.
# Stand-in add-ons (debug hook testAddons): Add-on A answers at once with a 4K DV and a 1080p source, Add-on B
# 6 s later with a 4K SDR source; testAddonsEmpty makes Add-on A answer with none. Read from the debug log tag MarqueeOrder.
#  S1 the player is started with Add-on A's source under 1 s after Add-on A answered, before Add-on B answers
#  S2 the source played is the first of Add-on A's list (its top-ranked), not Add-on B's
#  S4 after play started, Add-on B's late source is still added to the sources list
#  S3 Add-on A answers with none: nothing starts until Add-on B answers, then its top source plays
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
mkdir -p "$OUT"
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
# "<epoch seconds> <message>" per MarqueeOrder line, provider part of keys stripped
log() { $A logcat -d -v epoch -s MarqueeOrder:D | grep MarqueeOrder | sed -E 's/@Add-on [A-Z]//g; s/^ *([0-9.]+) .*MarqueeOrder *: */\1 /'; }
at() { log | grep -m1 "$1" | cut -d' ' -f1; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
home() { $A shell am start -n $HOME_ACT --ez testAddons true --es testProviders "''" "$@" >/dev/null; sleep 2; }
title() { $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" --ez autoplay true >/dev/null; sleep 7.5; }

# S1, S2, S4: Add-on A answers with sources
stop; home --ez testAddonsEmpty false; $A logcat -c; title
log > "$OUT/s1-log.txt"
ta=$(at 'answered a,'); tp=$(at 'autoplay '); tt=$(at 'answered b,')
played=$(log | grep -m1 'autoplay ' | sed 's/^[0-9.]* autoplay \([^ ]*\).*/\1/')
top=$(log | grep -m1 'answered a,' | sed 's/.*listed: \([^ ]*\).*/\1/')
dt=$(awk -v a="$ta" -v p="$tp" 'BEGIN { if (a == "" || p == "") print "none"; else printf "%.2f", p - a }')
before=$(awk -v p="$tp" -v t="$tt" 'BEGIN { print (p != "" && (t == "" || p < t)) ? 1 : 0 }')
ok=$(awk -v d="$dt" 'BEGIN { print (d != "none" && d >= 0 && d < 1) ? 1 : 0 }')
[ "$ok" = 1 ] && [ "$before" = 1 ] && res S1 1 "played $dt s after Add-on A answered, before Add-on B" || res S1 0 "dt '$dt', before Add-on B '$before'"
case "$played" in a.2160p.DV.mkv) [ "$played" = "$top" ] && res S2 1 "played $played = Add-on A's top ($top)" || res S2 0 "played $played, top $top";; *) res S2 0 "played '$played', top '$top'";; esac
log | grep -q 'answered b, listed: .*b.2160p.mkv' && res S4 1 "$(log | grep -m1 'answered b,' | cut -d' ' -f2-)" || res S4 0 "Add-on B's source not listed after play"

# S3: Add-on A answers with none
stop; home --ez testAddonsEmpty true; $A logcat -c; title
log > "$OUT/s3-log.txt"
tp=$(at 'autoplay '); tt=$(at 'answered b,')
played=$(log | grep -m1 'autoplay ' | sed 's/^[0-9.]* autoplay \([^ ]*\).*/\1/')
n=$(log | grep -c 'autoplay ')
after=$(awk -v p="$tp" -v t="$tt" 'BEGIN { print (p != "" && t != "" && p >= t) ? 1 : 0 }')
[ "$after" = 1 ] && [ "$played" = b.2160p.mkv ] && [ "$n" = 1 ] && res S3 1 "nothing on Add-on A's empty answer; played $played once, after Add-on B answered" || res S3 0 "played '$played' ($n times), after Add-on B '$after'"

$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --ez testAddons false --ez testAddonsEmpty false >/dev/null
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
exit $fail
