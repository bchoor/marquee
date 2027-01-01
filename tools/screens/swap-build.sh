#!/usr/bin/env bash
# Puts a debug APK on an emulator that already has a signed-in debug build, keeping the sign-in, even when
# the two were signed with different keys. It copies the app's own data out (debug builds allow run-as),
# reinstalls and copies it back. Use only on a throwaway copy of an emulator, never on a TV: it uninstalls.
#   tools/screens/swap-build.sh <emulator serial> <apk>
set -euo pipefail
serial=${1:?usage: swap-build.sh <emulator serial> <apk>}; apk=${2:?usage: swap-build.sh <emulator serial> <apk>}
case $serial in emulator-*) ;; *) echo "swap-build: $serial is not an emulator, stopping" >&2; exit 2 ;; esac
PKG=dev.icaruslab.marquee
A=(adb -s "$serial")
data=$(mktemp)
trap 'rm -f "$data"' EXIT
"${A[@]}" shell am force-stop $PKG </dev/null
"${A[@]}" exec-out run-as $PKG tar -cf - shared_prefs databases files </dev/null > "$data" ||
  { echo "swap-build: could not copy the data out (is the installed app a debug build?)" >&2; exit 1; }
tar -tf "$data" >/dev/null
"${A[@]}" uninstall $PKG </dev/null >/dev/null
"${A[@]}" install -g "$apk" </dev/null >/dev/null
"${A[@]}" shell run-as $PKG tar -xf - < "$data"
# the first start after an install can sit on a black screen: get it over with here, then leave the app stopped
"${A[@]}" shell monkey -p $PKG -c android.intent.category.LEANBACK_LAUNCHER --pct-syskeys 0 1 </dev/null >/dev/null 2>&1
sleep 20
"${A[@]}" shell am force-stop $PKG </dev/null
echo "swap-build: $(basename "$apk") installed, sign-in kept"
