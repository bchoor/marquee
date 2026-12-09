#!/bin/sh
# Pull the app's persistent log (LogFile.kt) from a device: tools/logs/pull.sh <adb serial> [package]
# Files land in ./logs/<serial>-<yyyymmdd-HHMMSS>/ (marquee.log is the newest; marquee.log.1 to .4 are older).
set -e
[ -n "$1" ] || { echo "usage: $0 <adb serial> [package, default dev.icaruslab.marquee]" >&2; exit 2; }
serial=$1
pkg=${2:-dev.icaruslab.marquee}
out=logs/$serial-$(date +%Y%m%d-%H%M%S)
mkdir -p "$out"
adb -s "$serial" pull "/sdcard/Android/data/$pkg/files/logs/." "$out/"
ls -l "$out"
