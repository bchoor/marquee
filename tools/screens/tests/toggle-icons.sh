#!/usr/bin/env bash
# My List and Watched read on or off from the icon alone (Bikram, 2026-11-30). Four agreed checks, under 2 minutes.
# The shared toggle painter logs each state it draws (debug tag MarqueeIcons: name, drawable, colour at rest);
# the button name is read from the focused node (uiautomator).
#  C1 movie page, film not on My List: outline bookmark-plus, grey, "My List"
#  C2 film on My List: filled bookmark-check, accent, "On My List" (seeded with testOnList: the emulator has no
#     Stremio account, so OK on My List cannot save)
#  C3 film not watched: outline eye, grey, "Mark as watched"
#  C4 OK on Watched: filled eye, green, "Watched"
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
TITLE_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.TitleActivity
mkdir -p "$OUT"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }
key() { $A shell input keyevent "$1"; sleep 0.5; }
focus_desc() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null | tr '>' '\n' | grep 'focused="true"' | grep -o 'content-desc="[^"]*"' | head -1 | sed 's/content-desc="//; s/"$//'; }
icons() { $A logcat -d -s MarqueeIcons:I | grep -o "$1 icon=[^ ]* tint=#[0-9A-F]*" | tail -1; }
shot() { $A shell screencap -p /sdcard/s.png; $A pull /sdcard/s.png "$OUT/$1.png" >/dev/null; }
open() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $TITLE_ACT --es id tt0111161 --es type movie --es name "'Test film'" "$@" >/dev/null; sleep 5; }
# Right from Play until the remote is on the button named [1] (at most 4 presses)
to() { for _ in 1 2 3 4; do [ "$(focus_desc)" = "$1" ] && return 0; key 22; done; [ "$(focus_desc)" = "$1" ]; }

open
to "My List"; d=$(focus_desc); l=$(icons "My List"); shot c1-list-off
[ "$d|$l" = "My List|My List icon=ic_mq_list_off tint=#FFA3A8B3" ] && res C1 1 "$d; $l" || res C1 0 "'$d'; '$l'"

to "Mark as watched"; d=$(focus_desc); l=$(icons "Mark as watched"); shot c3-watched-off
[ "$d|$l" = "Mark as watched|Mark as watched icon=ic_mq_watched_off tint=#FFA3A8B3" ] && res C3 1 "$d; $l" || res C3 0 "'$d'; '$l'"

key 23; sleep 1.5; d=$(focus_desc); l=$(icons "Watched"); key 21; shot c4-watched-on
[ "$d|$l" = "Watched|Watched icon=ic_mq_watched_on tint=#FF6FE3BC" ] && res C4 1 "$d; $l" || res C4 0 "'$d'; '$l'"

open --ez testOnList true
to "On My List"; d=$(focus_desc); l=$(icons "On My List"); key 22; shot c2-list-on
[ "$d|$l" = "On My List|On My List icon=ic_mq_list_on tint=#FFFF8A3D" ] && res C2 1 "$d; $l" || res C2 0 "'$d'; '$l'"

exit $fail
