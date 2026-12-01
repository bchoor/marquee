#!/usr/bin/env bash
# Launch profile picker (marquee PR #147), under 1 minute. No server is needed: only its address is set.
#  P1 a TV with a second profile, opened from the TV home screen: "Who's watching?" lists Main and Living room
#  P2 picking Living room makes it the profile: the next launch has it ticked
#  P4 Back on the picker keeps the last-used profile (Living room, still ticked on the next launch)
#  P5 the main profile named "Owner" shows as Owner in the picker
#  P7 a profile with no Trakt picture shows the letter ring (the app's debug log says which it drew)
#  P3 a TV with only Main: no picker, Home opens as before
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/profile-$1.xml"; $A exec-out screencap -p > "$OUT/profile-$1.png"; }
# waits up to $2 s for a text on screen
waittext() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do dump "$3"; grep -qF "$1" "$WORK/u.xml" && return 0; sleep 1; done; return 1; }
launch() { $A shell am force-stop $PKG; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $HOME_ACT >/dev/null; }

# --- P1: one other profile saved
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testServer http://10.0.2.2:18200 --es testProfile "''" --es testProfiles living-room >/dev/null; sleep 3
$A logcat -c
launch
if waittext "Who's watching?" 15 p1 && grep -qF 'text="Main"' "$WORK/u.xml" && grep -qF 'text="Living room"' "$WORK/u.xml"; then p1=1; else p1=0; fi
res P1 $p1 "picker lists Main and Living room"
# no server answers here, so neither profile has a Trakt picture: both rows draw the letter ring
if $A logcat -d -s MarqueeProfile:I | grep -qF "avatar Living room: letter"; then p7=1; else p7=0; fi
res P7 $p7 "no Trakt picture: the letter ring"

# --- P2: pick Living room (down once from Main), then the next launch has it ticked
$A shell input keyevent 20; sleep 1; $A shell input keyevent 23; sleep 3
launch
p2=0
if waittext "Who's watching?" 15 p2; then
  tr '>' '\n' < "$WORK/u.xml" | grep -F 'text="Living room"' | grep -qF 'checked="true"' && p2=1
fi
res P2 $p2 "Living room is the profile after picking it"

# --- P4: Back on the picker, then the next launch still has Living room
$A shell input keyevent 4; sleep 2
launch
p4=0
if waittext "Who's watching?" 15 p4; then
  tr '>' '\n' < "$WORK/u.xml" | grep -F 'text="Living room"' | grep -qF 'checked="true"' && p4=1
fi
res P4 $p4 "Back keeps the last-used profile"
$A shell input keyevent 4; sleep 1

# --- P5: the main profile has a name
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testMainName Owner >/dev/null; sleep 3
launch
if waittext "Who's watching?" 15 p5 && grep -qF 'text="Owner"' "$WORK/u.xml" && ! grep -qF 'text="Main"' "$WORK/u.xml"; then p5=1; else p5=0; fi
res P5 $p5 "the main profile shows by its name"
$A shell input keyevent 4; sleep 1

# --- P3: only Main
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testProfile "''" --es testProfiles "''" --es testMainName "''" >/dev/null; sleep 3
launch
sleep 6; dump p3
if grep -qF "Who's watching?" "$WORK/u.xml"; then p3=0; else p3=1; fi
res P3 $p3 "no picker with only Main"
exit $fail
