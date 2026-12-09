#!/usr/bin/env bash
# Settings follow-up (Bikram, 2026-12-03 11:24 PT), criteria D1-D3, under 2 minutes.
#  D1 Match frame rate is in Player (its first row), not in Audio & subtitles, and keeps its saved value (on)
#  D2 Audio & subtitles shows "Dim on HDR and Dolby Vision", off on a new install; OK turns it on
#  D3 an HDR10-tagged film: dim factor 1.0 (#FFFFFFFF) with the switch off, 0.58 (#FF939393) with it on;
#     an SDR film with it on: 1.0
# Read from the debug log tags MarqueeSettings and MarqueeSubs.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
# two 40 s films (over 1 MB, the player's dead-source floor): one HDR10, one plain SDR
# HDR10 as HEVC Main 10 with PQ in its SPS (Media3 1.5 reads the transfer from an HEVC SPS, not from an H.264 file's colr box)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=40 -c:v libx265 -preset ultrafast -b:v 1M -pix_fmt yuv420p10le -tag:v hvc1 \
  -x265-params "colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:log-level=error" -movflags +faststart "$WORK/hdr.mp4"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=40 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -movflags +faststart "$WORK/sdr.mp4"
(cd "$WORK" && exec python3 -I -m http.server 8096 >/dev/null 2>&1) & SP=$!
trap 'kill $SP 2>/dev/null; rm -rf "$WORK"' EXIT
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
key() { $A shell input keyevent "$1"; sleep 0.5; }
slog() { $A logcat -d -s MarqueeSettings:D | sed -n -E 's/.*MarqueeSettings[^:]*: //p'; }
last() { slog | grep "^section $1:" | tail -1 | sed "s/^section $1: //"; }
subs() { $A logcat -d -s MarqueeSubs:D | sed -n -E 's/.*MarqueeSubs[^:]*: //p'; }
dim() { subs | grep '^dim ' | tail -1; }
play() { $A shell am force-stop $PKG; $A logcat -c; $A shell am start -n $HOME_ACT --es testMovie tt0111161 --es testMovieUrl "http://10.0.2.2:8096/$1.mp4" >/dev/null
  local until=$(( $(date +%s) + 20 )); while [ "$(date +%s)" -lt "$until" ]; do subs | grep -q '^video hdr=' && { sleep 0.5; break; }; sleep 0.5; done
  subs | grep '^video' | tail -1 >> "$OUT/video.txt"; dim; }
echo "ready in $(( $(date +%s) - T0 )) s"

# D3 (off): new install (the Test workflow installs fresh), switch off, HDR film
off=$(play hdr)

# D1, D2: Settings, Down to Player, then Audio & subtitles; Right, Down x11 to the switch, OK
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testSettings 1 >/dev/null; sleep 3
key 20; p=$(last Player | cut -d'|' -f1 | sed 's/ *$//'); key 20
a1=$(last "Audio & subtitles")
key 22; for n in 1 2 3 4 5 6 7 8 9 10 11; do key 20; done; key 23; sleep 0.5
a2=$(last "Audio & subtitles")
$A shell screencap -p /sdcard/s.png; $A pull /sdcard/s.png "$OUT/d2-switch.png" >/dev/null
case "$p|$a1" in "Match frame rate=on|"*) case "$a1" in *"Match frame rate"*) res D1 0 "still in Audio & subtitles";; *) res D1 1 "Player starts with $p; not in Audio & subtitles";; esac;; *) res D1 0 "Player first row '$p'";; esac
d0=$(echo "$a1" | grep -o 'Dim on HDR and Dolby Vision=[a-z]*'); d1=$(echo "$a2" | grep -o 'Dim on HDR and Dolby Vision=[a-z]*')
[ "$d0" = "Dim on HDR and Dolby Vision=off" ] && [ "$d1" = "Dim on HDR and Dolby Vision=on" ] && res D2 1 "new install off; OK: on" || res D2 0 "'$d0' -> '$d1'"

# D3 (on): HDR film, then SDR film
on=$(play hdr); $A shell screencap -p /sdcard/s.png; $A pull /sdcard/s.png "$OUT/d3-hdr-dimmed.png" >/dev/null
sdr=$(play sdr)
case "$off|$on|$sdr" in "dim factor=1.0 hdr=true text=#FFFFFFFF|dim factor=0.58 hdr=true text=#FF939393|dim factor=1.0 hdr=false text=#FFFFFFFF") res D3 1 "off: $off; on: $on; SDR: $sdr";; *) res D3 0 "off: '$off'; on: '$on'; SDR: '$sdr'; video: $(paste -sd'|' "$OUT/video.txt")";; esac

$A shell am force-stop $PKG
echo "test took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
grep -q '^FAIL' "$OUT/result.txt" && exit 1 || exit 0
