#!/usr/bin/env bash
# The screen thread only draws. Opens a film whose add-on answers with SOURCES sources, on the build without the
# change (BASE_APK) and with it (APK), RUNS times each, and reads MainWatch (debug builds log every main-thread
# message over 16 ms for a page's first 15 s). FAIL when the change's longest message or its total busy time grows
# by more than half and by more than 100 ms (150 ms in total: emulator noise). NOT VERIFIED (exit 2) when the
# sources never reached the page. Uninstalls the app first: a blank throwaway emulator only.
set -u -o pipefail
P=dev.icaruslab.marquee
OUT=${OUT:-mainthread}
BASE_APK=${BASE_APK:?the debug APK without the change}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
SOURCES=${SOURCES:-1000}
RUNS=${RUNS:-3}
PORT=${PORT:-8791}
case "${ADB_SERIAL:=$(adb get-serialno)}" in emulator-*) ;; *) echo "emulators only"; exit 2 ;; esac
export ANDROID_SERIAL=$ADB_SERIAL
mkdir -p "$OUT"
python3 -I "$(dirname "$0")/mainthread-standin.py" "$PORT" "$SOURCES" & server=$!
trap 'kill $server 2>/dev/null' EXIT

one() { # apk, log file
  adb uninstall $P </dev/null >/dev/null 2>&1
  adb install "$1" </dev/null >/dev/null || exit 2
  adb shell am start -n $P/$P.marquee.HomeActivity --es testStremio "http://10.0.2.2:$PORT/api" </dev/null >/dev/null
  sleep 20
  adb logcat -c </dev/null
  adb shell am start -n $P/$P.marquee.TitleActivity --es id tt0111161 --es type movie --es name "'The Shawshank Redemption'" </dev/null >/dev/null
  sleep 25
  adb logcat -d -s Marquee </dev/null > "$2"
  adb exec-out screencap -p </dev/null > "${2%.log}.png"
}
for i in $(seq "$RUNS"); do
  one "$BASE_APK" "$OUT/base-$i.log"
  one "$APK" "$OUT/change-$i.log"
done

python3 -I - "$OUT" "$SOURCES" "$RUNS" <<'PY' | tee "$OUT/summary.md"
import re, statistics, sys
out, sources, runs = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
res = {}
for side in ("base", "change"):
    longest, total, lines = [], [], []
    for i in range(1, runs + 1):
        text = open(f"{out}/{side}-{i}.log", errors="replace").read()
        busy = [(int(m[1]), m[0]) for m in (re.search(r"main busy (\d+) ms.*", l) for l in text.splitlines()) if m]
        if "mq.merge" not in text:
            print(f"NOT VERIFIED: the sources never reached the page ({side} run {i})")
            sys.exit(2)
        longest.append(max((ms for ms, _ in busy), default=0))
        total.append(sum(ms for ms, _ in busy))
        lines += busy
    res[side] = (statistics.median(longest), statistics.median(total), sorted(lines, reverse=True)[:5])
    print(f"{side}: longest message {res[side][0]} ms (runs {longest}), busy in all {res[side][1]} ms (runs {total})")
fails = []
for k, what, floor in ((0, "longest message", 100), (1, "busy time", 150)):
    a, b = res["base"][k], res["change"][k]
    if b - a > floor and b > a * 1.5:
        fails.append(f"{what} {a} -> {b} ms")
print("FAIL: " + "; ".join(fails) if fails else "PASS")
for side in res:
    print(f"\nlongest on {side}:")
    for _, l in res[side][2]:
        print("    " + l[:300])
sys.exit(1 if fails else 0)
PY
