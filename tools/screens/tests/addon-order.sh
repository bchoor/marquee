#!/usr/bin/env bash
# Settings > Add-ons order (Bikram, 2026-11-29), the six agreed checks (C3 is read from the diff), under 2 minutes.
# Stand-in add-ons (debug hook testAddons): AIOStreams answers at once with a 4K DV and a 1080p source; Torrentio
# answers 6 s later with a 4K SDR source. Read from the focused node (uiautomator) and the debug log tag MarqueeOrder.
#  C1 Settings > Add-ons numbers only the add-ons that give sources, Torrentio first: "1 Torrentio | 2 AIOStreams | · Cinemeta"
#  C5 title page, remote left on the WILL PLAY card: Torrentio's late 4K takes the star and the focus goes with it
#  C6 same, remote moved to the 1080p card first: focus stays on that card, only the star moves
#  C2 OK on Torrentio's number, Down, OK: order saved as aio,torrentio and still so after Settings is reopened
#  C7 Torrentio's late card moves with the list's stock animation ("anim move" logged during C5)
#  C4 with that order, the title's WILL PLAY stays on AIOStreams' 4K after Torrentio answers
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
log() { $A logcat -d -s MarqueeOrder:I | grep MarqueeOrder | sed "s/@[A-Za-z0-9+]*//g"; }
key() { $A shell input keyevent "$1"; sleep 0.4; }
focus_desc() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'focused="true"' | grep -o 'content-desc="[^"]*"' | head -1; }
stop() { $A shell am force-stop $PKG; $A logcat -c; }
home() { $A shell am start -n $HOME_ACT "$@" >/dev/null; sleep 2; }
title() { $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" >/dev/null; sleep 1.5; }
will() { log | grep -o 'will was=[^ ]* now=[^ ]*' | tail -1 | sed 's/.* now=//'; }
# the render where Torrentio's late 4K arrived: "focus was=<card the remote was on> now=<card after> will was=.. now=torrentio.."
arrival() { log | grep 'now=torrentio.2160p.mkv' | grep -v 'will was=torrentio' | tail -1 | grep -o 'focus was=[^ ]* now=[^ ]*'; }
settings_rows() { home "$@" --es testSettings 1; key 20; key 20; key 22; sleep 0.5; log | grep -o 'rows: .*' | tail -1; }

# C1 (one launch sets the stand-ins and opens Settings)
stop; r=$(settings_rows --ez testAddons true)
case "$r" in "rows: 1 Torrentio | 2 AIOStreams | · Cinemeta") res C1 1 "$r";; *) res C1 0 "'$r'";; esac

# C5: Down from Play lands on the first card, AIOStreams' 4K (WILL PLAY until Torrentio answers 6 s in)
stop; title; key 20; sleep 6.5; a=$(arrival); after=$(focus_desc); w=$(will)
case "$a|$after|$w" in 'focus was=aio.2160p.DV.mkv '*'|'*Torrentio*'|torrentio.2160p.mkv') res C5 1 "$a ($after), will $w";; *) res C5 0 "'$a' ($after), will $w";; esac
m=$(log | grep -o 'anim move [^ ]*' | tail -1)
case "$m" in "anim move "?*) res C7 1 "$m";; *) res C7 0 "'$m'";; esac
$A shell screencap -p /sdcard/c5.png; $A pull /sdcard/c5.png "$OUT/c5-late-arrival.png" >/dev/null

# C6: Down, Down (the panel is a column): the remote is on AIOStreams' 1080p card when Torrentio answers
stop; title; key 20; key 20; sleep 6.5; a=$(arrival); w=$(will)
case "$a|$w" in 'focus was=aio.1080p.mkv now=aio.1080p.mkv|torrentio.2160p.mkv') res C6 1 "$a, will $w";; *) res C6 0 "'$a', will $w";; esac

# C2
stop; settings_rows >/dev/null; key 23; key 20; key 23
saved=$(log | grep -o 'order: .*' | tail -1)
stop; r=$(settings_rows)
if [ "$saved" = "order: test.aio,test.torrentio" ] && [ "$r" = "rows: 1 AIOStreams | 2 Torrentio | · Cinemeta" ]; then res C2 1 "$saved; reopened $r"; else res C2 0 "'$saved'; reopened '$r'"; fi
$A shell screencap -p /sdcard/c2.png; $A pull /sdcard/c2.png "$OUT/c2-addons-order.png" >/dev/null

# C4
stop; title; sleep 6.5; w=$(will)
if [ "$w" = "aio.2160p.DV.mkv" ]; then res C4 1 "will $w"; else res C4 0 "will '$w'"; fi

home --ez testAddons false
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
