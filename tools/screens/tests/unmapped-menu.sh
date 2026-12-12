#!/usr/bin/env bash
# An extension with no profile mapping: a profile it has no rows for gets no entry in the side menu.
# The real marquee-server is built from this checkout and run with a stand-in extension (tools/screens/ext-standin.py:
# one row for the main profile, none for any other). Stand-ins only.
#  M1 main profile (the extension has rows for it): the side menu lists Hulu
#  M2 profile "bea" (no rows): the side menu has no Hulu entry
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-unmapped}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d); mkdir -p "$OUT"; : > "$OUT/result.txt"
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
fail=0
texts() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/$1.xml"; $A exec-out screencap -p > "$OUT/$1.png"; grep -o ' text="[^"]*"' "$WORK/u.xml"; }
MS="$(git rev-parse --show-toplevel)/server"
(cd "$MS" && CGO_ENABLED=0 go build -o "$WORK/server" ./cmd/marquee-server)
python3 -I "$(git rev-parse --show-toplevel)/tools/screens/ext-standin.py" 18201 & EX=$!
mkdir -p "$WORK/data"
SERVER_LISTEN=0.0.0.0:18200 SERVER_TOKEN=test-token SERVER_DATA="$WORK/data" SERVER_UI="$WORK" SCRUB_ENABLED=false MARQUEE_EXTENSIONS=hulu=http://127.0.0.1:18201 \
  "$WORK/server" >"$OUT/server.log" 2>&1 & SV=$!
trap 'kill $EX $SV 2>/dev/null' EXIT
sleep 2
show() {  # $1 profile, $2 name for the screenshots
  $A shell am force-stop $PKG
  $A shell am start -n $HOME_ACT --es testServer http://10.0.2.2:18200 --es testServerToken test-token --es testExtensions "hulu=Hulu" --es testProfile "$1" >/dev/null; sleep 3
  $A shell am force-stop $PKG
  $A shell am start -n $HOME_ACT >/dev/null; sleep 12
  $A shell input keyevent 21; sleep 1   # the side menu, with its names
  texts "$2"
}
t=$(show "''" m1-main)
printf '%s' "$t" | grep -qF 'text="Hulu"' && res M1 1 "main profile: Hulu in the side menu" || res M1 0 "main profile: $(printf '%s' "$t" | tr '\n' ' ')"
t=$(show bea m2-bea)
if printf '%s' "$t" | grep -qF 'text="Settings"' && ! printf '%s' "$t" | grep -qF 'Hulu'; then res M2 1 "profile bea: no Hulu in the side menu"; else res M2 0 "profile bea: $(printf '%s' "$t" | tr '\n' ' ')"; fi
exit $fail
