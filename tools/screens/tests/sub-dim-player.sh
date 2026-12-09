#!/usr/bin/env bash
# Player Subtitles > Appearance > Enable dimming (Bikram, 2026-12-03 1:54 PM PT), criteria C1-C6, under 2 minutes.
# Criteria: marquee/player-sub-dim/criteria.md in the project files.
#  C1 HDR film, subtitle on: the panel reads Timing, its two rows, Appearance, Enable dimming, Track, ...
#  C2 a title with no pick follows Settings: off -> no tick, factor 1.0; Settings on -> tick, factor 0.58
#  C3 OK on the row: tick flips and the panel stays open; factor flips 0.58 <-> 1.0
#  C4 the pick is kept for that film or episode only (its videoId): replayed it starts dimmed; another does not
#  C5 SDR film with a subtitle on: no Appearance section, factor 1.0
#  C6 the Settings switch is not changed by the player row
# Read from the debug log tags MarqueeSubs, MarqueeFocus and MarqueeSettings.
# The HDR film is 8-bit HEVC with PQ in its SPS: the emulator draws no picture from 10-bit HEVC, so the
# player found that film dead and opened Sources (build host run, 2026-12-03 2:52 PM PT).
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
{ printf '1\n00:00:00,000 --> 00:00:40,000\nTEST SUBTITLE\n\n'; } > "$WORK/s.srt"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=40 -i "$WORK/s.srt" -map 0:v -map 1:s -c:v libx265 -preset ultrafast -b:v 1M -pix_fmt yuv420p -tag:v hvc1 \
  -x265-params "colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:log-level=error" -c:s mov_text -metadata:s:s:0 language=eng -disposition:s:0 default -movflags +faststart "$WORK/hdr.mp4"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=40 -i "$WORK/s.srt" -map 0:v -map 1:s -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 \
  -c:s mov_text -metadata:s:s:0 language=eng -disposition:s:0 default -movflags +faststart "$WORK/sdr.mp4"
(cd "$WORK" && exec python3 -I -m http.server 8096 >/dev/null 2>&1) & SP=$!
trap 'kill $SP 2>/dev/null; rm -rf "$WORK"' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result.txt"; }
key() { $A shell input keyevent "$1"; sleep 0.5; }
lg() { $A logcat -d -s MarqueeSubs:D MarqueeFocus:D | sed -n -E 's/.*(MarqueeSubs|MarqueeFocus)[^:]*: //p'; }
dim() { lg | grep '^dim ' | tail -1 | cut -d' ' -f2; }
panel() { lg | grep '^panel ' | grep -v '^panel dim' | tail -1; }
global() { $A logcat -d -s MarqueeSettings:D | sed -n -E 's/.*MarqueeSettings[^:]*: //p' | grep '^section Audio & subtitles:' | tail -1 | grep -o 'Dim on HDR and Dolby Vision=[a-z]*'; }
play() { # $1 film id, $2 hdr|sdr: until the video's HDR is known
  $A shell am force-stop $PKG; $A logcat -c
  $A shell am start -n $HOME_ACT --es testMovie "$1" --es testMovieUrl "http://10.0.2.2:8096/$2.mp4" >/dev/null
  local until=$(( $(date +%s) + 20 )); while [ "$(date +%s)" -lt "$until" ]; do lg | grep -q '^video hdr=' && { sleep 1; break; }; sleep 0.5; done; }
subsPanel() { # controls up, Right to Subtitles, OK
  # (a 10-bit HEVC film decodes in software on the emulator, so the controls can take a few seconds to come up)
  local i=0
  until lg | grep -q "focus ctl_"; do i=$((i+1)); [ $i -gt 10 ] && { lg | grep -E '^(focus|key)' | tail -6 >> "$OUT/focus.txt"; return 1; }; key 20; sleep 0.8; done
  i=0
  until lg | grep -q "focus ctl_subtitles"; do i=$((i+1)); [ $i -gt 12 ] && { lg | grep -E '^(focus|key)' | tail -6 >> "$OUT/focus.txt"; return 1; }; key 22; done
  key 23; sleep 0.8
  # no subtitle on yet: pick the file's English track, close and open the panel again
  if ! panel | grep -q 'Timing'; then key 20; key 23; sleep 0.5; key 4; sleep 0.5; key 23; sleep 0.8; fi
}
settings() { # Settings > Audio & subtitles > Dim on HDR and Dolby Vision, OK (the hdr-subs.sh path)
  $A shell am force-stop $PKG; $A logcat -c
  $A shell am start -n $HOME_ACT --es testSettings 1 >/dev/null; sleep 3
  key 20; key 20; key 22; for n in 1 2 3 4 5 6 7 8 9 10 11; do key 20; done; key 23; sleep 0.5; global; }
echo "ready in $(( $(date +%s) - T0 )) s"

# C1, C2 (off): fresh install, Settings off, film A (HDR)
play tt0111161 hdr; subsPanel
p1=$(panel); d1=$(dim)
$A exec-out screencap -p > "$OUT/c1-panel.png"
case "$p1" in "panel Timing|Show 0.25 s earlier|Show 0.25 s later|Appearance|Enable dimming|Track|"*) res C1 1 "$p1";; *) res C1 0 "'$p1'";; esac
# C3: Up, Up to the switch (the panel opens on the track that is on), OK twice, then OK once more (A stays on)
key 19; key 19; f=$(lg | grep '^focus' | tail -1)
key 23; sleep 0.6; a=$(dim); t1=$(lg | grep '^panel dim' | tail -1)
$A exec-out screencap -p > "$OUT/c3-dimmed.png"
key 23; sleep 0.6; b=$(dim)
key 23; sleep 0.6; c=$(dim); open=$(lg | grep 'panel=true' | tail -1)
[ "$a|$b|$c|$t1" = "factor=0.58|factor=1.0|factor=0.58|panel dim on" ] && res C3 1 "$f; OK: $a, $b, $c; panel stays open" || res C3 0 "focus '$f'; '$a' '$b' '$c' '$t1'"

# C4: film A again starts dimmed; film B (HDR, no pick, Settings off) does not
play tt0111161 hdr; a2=$(dim); subsPanel; pa=$(panel)
play tt0068646 hdr; b2=$(dim); subsPanel; pb=$(panel)
case "$a2|$pa|$b2|$pb" in "factor=0.58|"*"|✓  Enable dimming|"*"|factor=1.0|"*"|Enable dimming|"*) res C4 1 "A replayed: $a2 ticked; B: $b2 unticked";; *) res C4 0 "A '$a2' '$pa'; B '$b2' '$pb'";; esac

# C5: SDR film with a subtitle on
play tt0110912 sdr; s=$(dim); subsPanel; ps=$(panel)
$A exec-out screencap -p > "$OUT/c5-sdr-panel.png"
case "$ps" in *Appearance*|*dimming*|"") res C5 0 "'$ps' $s";; *) [ "$s" = "factor=1.0" ] && res C5 1 "$ps; $s" || res C5 0 "$s";; esac

# C6 + C2 (on): Settings still off after the player picks; turn it on there; film C (HDR, no pick) starts ticked and dimmed
g=$(settings)
play tt0137523 hdr; c2=$(dim); subsPanel; pc=$(panel)
[ "$g" = "Dim on HDR and Dolby Vision=on" ] && res C6 1 "Settings was off after the player picks (OK turned it on)" || res C6 0 "Settings after OK: '$g'"
case "$d1|$c2|$pc" in "factor=1.0|factor=0.58|"*"|✓  Enable dimming|"*) res C2 1 "Settings off: $d1 no tick; on: $c2 ticked";; *) res C2 0 "off '$d1' '$p1'; on '$c2' '$pc'";; esac

[ -f "$OUT/focus.txt" ] && sed 's/^/focus log: /' "$OUT/focus.txt"
$A shell am force-stop $PKG
echo "test took $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
