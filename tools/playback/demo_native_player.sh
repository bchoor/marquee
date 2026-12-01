#!/usr/bin/env bash
# Records a 1080p verification MP4 + keyframe PNGs of the clean-room WatchActivity on the
# Android TV emulator. Runs in under 90 seconds total.
set -euo pipefail

OUT="${1:-demo}"
mkdir -p "$OUT"
PORT=18099
WORK="$(mktemp -d)"
SERVE_PID=""
REC_PID=""

cleanup() {
  [ -n "$SERVE_PID" ] && kill "$SERVE_PID" 2>/dev/null || true
  adb reverse --remove "tcp:$PORT" 2>/dev/null || true
  rm -rf "$WORK"
}
trap cleanup EXIT

echo "=== 1. Generating 120s 1080p test film + embedded subtitles + Roku BIF ==="
cat > "$WORK/subs.srt" <<'SRT'
1
00:00:01,000 --> 00:00:45,000
Marquee clean-room Media3 player - zero-freeze subtitles active

2
00:00:45,500 --> 00:01:55,000
Live scrubbing and right-edge sheets over 1080p playback
SRT

ffmpeg -y -hide_banner -loglevel error \
  -f lavfi -i "testsrc2=size=1920x1080:rate=24:duration=120" \
  -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=120" \
  -i "$WORK/subs.srt" \
  -map 0:v -map 1:a -map 2:s \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -b:v 1400k -g 48 \
  -c:a aac -ac 2 -b:a 128k \
  -c:s mov_text -metadata:s:s:0 language=eng -metadata:s:s:0 title="English" \
  -movflags +faststart "$WORK/film.mp4"

mkdir -p "$WORK/thumbs"
ffmpeg -y -hide_banner -loglevel error -i "$WORK/film.mp4" -vf "fps=1/10,scale=320:180" -q:v 4 "$WORK/thumbs/f%03d.jpg"

python3 - "$WORK/thumbs" "$WORK/preview.bif" <<'PY'
import glob, struct, sys

frames = sorted(glob.glob(sys.argv[1] + "/f*.jpg"))
blobs = [open(p, "rb").read() for p in frames]
count = len(blobs)
header = bytearray(64)
header[0:8] = bytes([0x89, 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A])
struct.pack_into("<III", header, 8, 0, count, 1000)

offset = 64 + (count + 1) * 8
table = bytearray()
for i, b in enumerate(blobs):
    table += struct.pack("<II", i * 10, offset)
    offset += len(b)
table += struct.pack("<II", 0xFFFFFFFF, offset)

with open(sys.argv[2], "wb") as out:
    out.write(header)
    out.write(table)
    for b in blobs:
        out.write(b)
print(f"Wrote BIF with {count} frames ({offset} bytes)")
PY

ls -lh "$WORK/film.mp4" "$WORK/preview.bif"

python3 -m http.server "$PORT" --bind 127.0.0.1 --directory "$WORK" > "$WORK/http.log" 2>&1 &
SERVE_PID=$!
adb reverse "tcp:$PORT" "tcp:$PORT"

key() { adb shell input keyevent "$1"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }

echo "=== 2. Launching WatchActivity and recording 1080p demo ==="
adb logcat -c
adb shell rm -f /sdcard/marquee_native_player_demo.mp4
adb shell screenrecord --size 1920x1080 --bit-rate 6000000 --time-limit 45 /sdcard/marquee_native_player_demo.mp4 &
REC_PID=$!
sleep 1

STREAM_JSON='{"url":"http://127.0.0.1:18099/film.mp4","title":"Dune: Part Two","badgeLine":"4K DV · Dolby Digital 5.1","localCopy":true,"provider":"Jellyfin","clock":true,"startMs":15000,"bifUrl":"http://127.0.0.1:18099/preview.bif"}'
adb shell "am start -n com.bchoor.marquee/com.bchoor.marquee.player.WatchActivity --es stream '$STREAM_JSON'"
sleep 4
adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | grep -q "WatchActivity" || { echo "ERROR: WatchActivity not in foreground!"; adb logcat -d | tail -n 60; exit 1; }

# 1. Reveal borderless v3 overlay
key KEYCODE_DPAD_UP
sleep 1.2
shot 01-overlay

# 2. Scrub right across tangerine timeline with floating BIF preview card
key KEYCODE_DPAD_UP
sleep 0.4
key KEYCODE_DPAD_RIGHT
sleep 0.4
key KEYCODE_DPAD_RIGHT
sleep 0.4
key KEYCODE_DPAD_RIGHT
sleep 0.4
key KEYCODE_DPAD_RIGHT
sleep 0.3
shot 02-scrub-preview
# Let 1s settle debounce commit the seek cleanly while staying playing
sleep 1.4

# 3. Walk bottom dock icons left-to-right showing white pill focus + centered hint
key KEYCODE_DPAD_DOWN
sleep 0.4
for _ in 1 2 3 4 5 6 7 8; do
  key KEYCODE_DPAD_RIGHT
  sleep 0.35
done
# Now focused on Audio (index: Play=0, Restart=1, Rew=2, Fwd=3, Stats=4, Picture=5, Speed=6, Subs=7, Audio=8)
shot 03-focus-audio

# 4. Open Audio sheet and pick Dialogue boost
key KEYCODE_DPAD_CENTER
sleep 0.9
shot 04-audio-sheet
key KEYCODE_DPAD_DOWN
sleep 0.4
key KEYCODE_DPAD_CENTER
sleep 0.9

# 5. Move left to Subtitles and open Subtitles sheet
key KEYCODE_DPAD_LEFT
sleep 0.4
key KEYCODE_DPAD_CENTER
sleep 0.9
shot 05-subtitles-sheet
key KEYCODE_BACK
sleep 0.6

# 6. Move left to Stats (Subs=7 -> Speed=6 -> Picture=5 -> Stats=4) and open Nerd Stats + toggle Details
key KEYCODE_DPAD_LEFT
sleep 0.3
key KEYCODE_DPAD_LEFT
sleep 0.3
key KEYCODE_DPAD_LEFT
sleep 0.4
key KEYCODE_DPAD_CENTER
sleep 1.2
shot 06-stats-panel
key KEYCODE_DPAD_CENTER
sleep 1.0
shot 07-stats-details
key KEYCODE_BACK
sleep 0.8

# 7. Stop recording cleanly and pull video + logs
adb shell pkill -2 screenrecord || true
wait "$REC_PID" 2>/dev/null || true
sleep 2
adb pull /sdcard/marquee_native_player_demo.mp4 "$OUT/marquee_native_player_demo.mp4"
adb logcat -d > "$OUT/logcat.txt"

if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt"; then
  echo "ERROR: Crash detected in logcat!"
  grep -A 25 "FATAL EXCEPTION" "$OUT/logcat.txt"
  exit 1
fi

ls -lh "$OUT"
echo "=== Demo video and screenshots captured cleanly ==="
