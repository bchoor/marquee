#!/usr/bin/env bash
# Server plugins (marquee PR #147, marquee-server PR #28): the two emulator criteria, under 2 minutes. The real
# marquee-server and its public example plugin are built and run on this machine; the emulator reaches them at 10.0.2.2.
#  C10 off by default: a server that has a plugin, none turned on on the TV: Home shows none of its rows and the
#      side menu has no entry for it
#  C6  the example plugin end to end through the server: signed in (its fake device code), turned on, its page shows
#      its row ("Hello, default"), and its clear episode plays (first frame)
# Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi | tee -a "$OUT/result.txt"; [ "$2" = 1 ] || fail=1; }
texts() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null > "$WORK/u.xml"; cp "$WORK/u.xml" "$OUT/plugins-$1.xml"; $A exec-out screencap -p > "$OUT/plugins-$1.png"; grep -o ' text="[^"]*"' "$WORK/u.xml"; }
# waits up to $2 s for a text on screen
waittext() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do texts "$3" | grep -qF "$1" && return 0; sleep 1; done; return 1; }

# --- the server and the example plugin, from marquee-server (the plugin branch until it merges, then main)
T0=$(date +%s)
git clone -q --depth 1 -b claude/project-thread-ig6s0a https://github.com/bchoor/marquee-server "$WORK/ms" 2>/dev/null \
  || git clone -q --depth 1 https://github.com/bchoor/marquee-server "$WORK/ms"
(cd "$WORK/ms" && CGO_ENABLED=0 go build -o "$WORK/server" ./cmd/marquee-server & cd "$WORK/ms" && CGO_ENABLED=0 go build -o "$WORK/example" ./examples/plugin-example & wait)
echo "server built in $(( $(date +%s) - T0 )) s"
PLUGIN_LISTEN=127.0.0.1:18201 "$WORK/example" >"$OUT/example.log" 2>&1 &
EX=$!
mkdir -p "$WORK/data"
SERVER_LISTEN=0.0.0.0:18200 SERVER_DATA="$WORK/data" SERVER_UI="$WORK" SCRUB_ENABLED=false MARQUEE_PLUGINS=example=http://127.0.0.1:18201 \
  "$WORK/server" >"$OUT/server.log" 2>&1 &
SV=$!
trap 'kill $EX $SV 2>/dev/null' EXIT
sleep 2
H=http://127.0.0.1:18200/plugins/example
curl -s -XPOST $H/signin/start >/dev/null; curl -s -XPOST $H/signin/poll >/dev/null; curl -s -XPOST $H/signin/poll >/dev/null
curl -s $H/signin | tee -a "$OUT/result.txt"; echo

# --- C10: the server has the plugin, the TV has not turned it on
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testServer http://10.0.2.2:18200 --es testPlugins "''" >/dev/null; sleep 3
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT >/dev/null
waittext "Popular" 15 c10-home >/dev/null
$A shell input keyevent 21; sleep 1   # the side menu, with its names
t=$(texts c10-menu)
if printf '%s' "$t" | grep -qF 'text="Settings"' && ! printf '%s' "$t" | grep -qF 'Example' && ! printf '%s' "$t" | grep -qF 'Hello,'; then
  res C10 1 "plugin off: no Example menu entry, no Hello row"; else res C10 0 "plugin off: $(printf '%s' "$t" | grep -E 'Example|Hello|Settings' | tr '\n' ' ')"; fi

# --- C6: turned on, its page, its clear episode plays
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testPlugins "example=Example" >/dev/null; sleep 3
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es page plugin:example >/dev/null
if waittext "Hello, default" 20 c6-page; then page=1; else page=0; fi
res C6a $page "the plugin's page shows its row"
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $TITLE_ACT --es id example:s1 --es type series --es name "'Test_Pattern'" --es videoId example:s1:1:1 --ez autoplay true >/dev/null
played=0; until=$(( $(date +%s) + 35 ))
while [ "$(date +%s)" -lt "$until" ]; do
  if $A logcat -d -s MarqueeFallback:D | grep -q "first frame"; then played=1; break; fi; sleep 1
done
$A exec-out screencap -p > "$OUT/plugins-c6-play.png"
res C6b $played "the clear episode's first frame (MarqueeFallback log)"
# on a failure, what the app said (the run's log is all a reviewer gets)
[ $played = 1 ] || { $A logcat -d -s MarqueeFallback:D MarqueeWatchNext:D MarqueeProvider:D AndroidRuntime:E ExoPlayerImplInternal:E | tail -30; texts c6-fail | head -20; }
echo "total $(( $(date +%s) - T0 )) s"
exit $fail
