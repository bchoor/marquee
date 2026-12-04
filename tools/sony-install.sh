#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# The ONLY way to install Marquee on the Sony TV. Run it from the MacBook Pro.
# Usage: tools/sony-install.sh v0.2.73
#
# Rules (Bikram): Marquee always lives on the Sony's USB drive, and is never uninstalled.
# A plain `adb install -r` moves it to internal storage (seen 2026-12-04), so this script
# pushes the APK and runs `pm install -r --install-location 2` instead. There is no
# uninstall anywhere in this script.
set -euo pipefail
TAG="${1:?usage: $0 vX.Y.Z}"
ADB=/opt/homebrew/bin/adb
DEV=192.168.4.196:5555
USB_UUID=7d172954-b5b6-4f64-a102-9b97a7273f88
PKG=com.bchoor.marquee
APK="$HOME/Downloads/marquee-arm32-$TAG.apk"
a() { "$ADB" -s "$DEV" "$@"; }

[ -f "$APK" ] || (cd "$HOME/Downloads" && gh release download "$TAG" --repo bchoor/marquee -p "marquee-arm32-$TAG.apk" --clobber)

"$ADB" connect "$DEV" | grep -q connected || { "$ADB" kill-server; "$ADB" connect "$DEV"; }

a push "$APK" /data/local/tmp/marquee.apk
a shell pm install -r --install-location 2 --user 0 /data/local/tmp/marquee.apk

P=$(a shell pm path "$PKG")
echo "$P"
a shell dumpsys package "$PKG" | grep -E "versionName|versionCode"
case "$P" in
  *"/mnt/expand/$USB_UUID/"*) echo "OK: on the USB drive" ;;
  *) echo "FAIL: not on the USB drive. Stop and report; never uninstall." >&2; exit 1 ;;
esac
