#!/usr/bin/env bash
# Repro: a film whose audio is FLAC (MKV), played through Play.start on the emulator (run by
# .github/workflows/playback.yml with script=flac.sh). One short MKV per FLAC layout; for each, the
# player runs 7 s, then the log is read for a player error or a dead process.
set -x
OUT=${OUT:-playback}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
# name:channels:sample_fmt (s16 = 16-bit FLAC, s32 = 24-bit FLAC)
VARIANTS="st16:2:s16 st24:2:s32 s51_16:6:s16 s51_24:6:s32 s71_24:8:s32"
for v in $VARIANTS; do
  n=${v%%:*}; r=${v#*:}; ch=${r%%:*}; fmt=${r#*:}
  ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=20 \
    -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=20" -ac "$ch" \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -c:a flac -sample_fmt "$fmt" -strict -2 "$WORK/$n.mkv"
  ffprobe -v error -show_entries stream=codec_name,channels,bits_per_raw_sample -of csv=p=0 "$WORK/$n.mkv" | tee -a "$OUT/fixtures.txt"
done
python3 -m http.server 8096 --directory "$WORK" </dev/null >/dev/null 2>&1 &
FILES=$!
trap 'kill $FILES 2>/dev/null' EXIT
sleep 1
log() { echo "$*" | tee -a "$OUT/result.txt"; }
T0=$(date +%s)
for v in $VARIANTS; do
  n=${v%%:*}
  $A shell am force-stop $PKG
  $A logcat -c
  $A shell am start -n $HOME_ACT --es testPlay "http://10.0.2.2:8096/$n.mkv" --ei testEp 1 --es testFile "$n.mkv" --el testFrom 0 >/dev/null
  sleep 7
  $A logcat -d -v time > "$OUT/log-$n.txt"
  alive=$($A shell pidof $PKG | wc -w)
  top=$($A shell dumpsys activity activities | grep -m1 -o 'topResumedActivity.*' | head -1)
  err=$(grep -E 'FATAL EXCEPTION|ExoPlaybackException|AudioSink|MediaCodec.*(Error|error)|DecoderException|signal [0-9]+ \(SIG' "$OUT/log-$n.txt" | head -5)
  echo "--- $n log"; grep -iE "flac|c2\.|OMX\.|Codec2|audio ?(decoder|track|sink)|ExoPlayer|PlayerActivity|Marquee|AndroidRuntime| E " "$OUT/log-$n.txt" | grep -v "ColorBuffer" | head -25
  $A exec-out screencap -p > "$OUT/shot-$n.png"
  if [ "$alive" -ge 1 ] && [ -z "$err" ]; then log "OK   $n: alive, no player error; $top"; else log "FAIL $n: alive=$alive; $top"; echo "$err" | tee -a "$OUT/result.txt"; fi
done
log "total $(( $(date +%s) - T0 )) s"
