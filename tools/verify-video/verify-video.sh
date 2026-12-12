#!/bin/bash
# verify-video.sh STEPS OUT.mp4 [APK]
# Records a captioned emulator video from a steps file: claims an emulator from the broker, installs APK when given,
# replays the steps by remote while the screen records, burns each step's caption into the video, releases the
# emulator. See README.md for the steps format and the environment it needs.
set -u
STEPS=$1; OUT=$2; APK=${3:-}
: "${BROKER_URL:?set BROKER_URL to the emulator broker}"
: "${ADB_SERVER_SOCKET:?set ADB_SERVER_SOCKET to the adb server that sees the emulators}"
export ADB_SERVER_SOCKET
ADB=${ADB:-adb}
PKG=${PKG:-dev.icaruslab.marquee}
LIMIT=${LIMIT:-170}
FONT=${FONT:-$(fc-match -f '%{file}' 'DejaVu Sans:bold' 2>/dev/null)}
WORK=$(mktemp -d)

claim=$(curl -s -m 90 -X POST "$BROKER_URL/claim?who=verify-video&snapshot=${SNAPSHOT:-clean}")
lease=$(printf '%s' "$claim" | python3 -c 'import sys,json;print(json.load(sys.stdin)["lease"])') || { echo "no emulator: $claim"; exit 1; }
slot=$(printf '%s' "$claim" | python3 -c 'import sys,json;print(json.load(sys.stdin)["slot"])')
port=$(curl -s -m 10 "$BROKER_URL/status" | python3 -c "import sys,json;print([s for s in json.load(sys.stdin)['slots'] if s['slot']==$slot][0]['adb_device_port'])")
SER=${ADB_HOST_IP:-127.0.0.1}:$port
trap 'curl -s -m 10 -X POST "$BROKER_URL/release?lease=$lease" >/dev/null; rm -rf "$WORK"' EXIT
$ADB connect "$SER" >/dev/null
for _ in $(seq 30); do [ "$($ADB -s "$SER" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 1; done
A() { $ADB -s "$SER" "$@" < /dev/null; }
if [ -n "$APK" ]; then A uninstall "$PKG" >/dev/null 2>&1; A install -r "$APK" | tail -1; fi
( while sleep 60; do curl -s -m 10 -X POST "$BROKER_URL/heartbeat?lease=$lease" >/dev/null; done ) & beat=$!

key() { case $1 in
  up) echo 19;; down) echo 20;; left) echo 21;; right) echo 22;; ok) echo 23;; back) echo 4;; del) echo 67;; home) echo 3;;
  *) echo "$1";; esac; }

# record, then replay the steps; each caption's start is its time from the recording's start
A shell rm -f /sdcard/verify.mp4
A shell screenrecord --time-limit "$LIMIT" --bit-rate 6000000 /sdcard/verify.mp4 & rec=$!
sleep 1.5; t0=$(date +%s.%N)
now() { python3 -c "print(round($(date +%s.%N)-$t0,2))"; }
: > "$WORK/caps"
while IFS= read -r line || [ -n "$line" ]; do
  set -- $line; [ $# -eq 0 ] && continue
  cmd=$1; shift; rest=${line#"$cmd"}; rest=${rest# }
  case $cmd in
    \#*) ;;
    caption) echo "$(now)	$rest" >> "$WORK/caps"; echo "[$(now)s] $rest";;
    key) for k in "$@"; do A shell input keyevent "$(key "$k")"; sleep "${KEY_GAP:-0.3}"; done;;
    keys) A shell input keyevent $(for k in "$@"; do key "$k"; done);;
    text) A shell input text "$(printf '%s' "$rest" | sed 's/ /%s/g')";;
    wait) sleep "$1";;
    start) A shell am start -W -n $rest >/dev/null;;
    shell) A shell "$rest";;
    *) echo "unknown step: $line";;
  esac
done < "$STEPS"
end=$(now); sleep 1
A shell pkill -INT screenrecord >/dev/null 2>&1; wait $rec 2>/dev/null; sleep 1
kill $beat 2>/dev/null
A pull /sdcard/verify.mp4 "$WORK/raw.mp4" >/dev/null || { echo "no recording"; exit 1; }

# one drawtext per caption, shown until the next one (the last until the end)
python3 - "$WORK/caps" "$end" "$FONT" > "$WORK/filter" <<'PY'
import sys
rows=[l.rstrip('\n').split('\t',1) for l in open(sys.argv[1]) if '\t' in l]
end=float(sys.argv[2])+5; font=sys.argv[3]; out=[]
for i,(t,txt) in enumerate(rows):
    b=float(rows[i+1][0]) if i+1<len(rows) else end
    txt=txt.replace('\\','\\\\').replace("'","’").replace(':','\\:').replace('%','\\%')
    out.append(f"drawtext=fontfile={font}:text='{txt}':enable='between(t,{t},{b})':x=(w-tw)/2:y=h-th-60:fontsize=44:fontcolor=white:box=1:boxcolor=black@0.65:boxborderw=18")
print(','.join(out) or 'null')
PY
mkdir -p "$(dirname "$OUT")"
ffmpeg -loglevel error -y -i "$WORK/raw.mp4" -vf "$(cat "$WORK/filter")" -c:v libx264 -preset veryfast -crf 26 -pix_fmt yuv420p -movflags +faststart "$OUT" && echo "wrote $OUT"
