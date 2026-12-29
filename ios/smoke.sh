#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
echo "Evidence: $out"
git rev-parse HEAD | tee "$out/revision"
type=${TYPE:-com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro}
runtime=${RUNTIME:-com.apple.CoreSimulator.SimRuntime.iOS-27-3}
device=$(xcrun simctl create MarqueeSmoke "$type" "$runtime")
echo "$device $type $runtime" | tee "$out/device"
app=dev.icaruslab.MarqueePhone
product="$out/Build/Products/Debug-iphonesimulator/Marquee.app"
xcodebuild -project ios/Marquee.xcodeproj -scheme Marquee -configuration Debug \
  -sdk iphonesimulator -destination "platform=iOS Simulator,id=$device" \
  -derivedDataPath "$out" SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= build \
  >"$out/build.log" 2>&1 || { tail -40 "$out/build.log"; exit 1; }
test -s "$product/signal.mp4"
test -s "$product/signal.mkv"
xcrun simctl bootstatus "$device" -b
xcrun simctl install "$device" "$product"
docs="$(xcrun simctl get_app_container "$device" "$app" data)/Documents"

run_phase() {
    phase=$1
    finish=$2
    shift 2
    log="$out/$phase.log"
    xcrun simctl launch "$device" "$app" -synthetic-store -run-smoke "$@" | tee "$out/$phase.pid"
    deadline=$((SECONDS + 90))
    while (( SECONDS < deadline )); do
        sleep 0.4
        test -f "$docs/$phase.log" || continue
        cp "$docs/$phase.log" "$log"
        if grep -q '^FAIL ' "$log"; then break; fi
        stage=$(awk '/^STAGE /{s=$2} END{print s}' "$log")
        if [[ -n "$stage" && ! -f "$out/$phase-$stage.png" ]]; then
            sleep 0.5
            xcrun simctl io "$device" screenshot "$out/$phase-$stage.png"
        fi
        if grep -q "^$finish" "$log"; then
            cat "$log"
            grep -q '^KEYCHAIN read OSStatus=' "$log"
            grep -qx 'PASS profile-library-catalog' "$log"
            grep -qx 'PASS search-response' "$log"
            grep -qx 'PASS mixed-sources-and-errors' "$log"
            grep -qx 'PASS media-selection' "$log"
            grep -qx 'PASS playback' "$log"
            return 0
        fi
    done
    echo "FAIL $phase (error or timeout)"
    cat "$log" 2>/dev/null || true
    xcrun simctl io "$device" screenshot "$out/$phase-failure.png"
    exit 1
}

(cd ios/SampleHLS && exec python3 serve.py "$out/port") &
service=$!
trap 'kill "$service" 2>/dev/null || true' EXIT
for attempt in {1..50}; do
    test -s "$out/port" && break
    sleep 0.1
done
test -s "$out/port"
export SIMCTL_CHILD_SMOKE_PORT="$(cat "$out/port")"
run_phase smoke 'SAVED '
for result in 'PASS hls' 'PASS retry-error' 'PASS lookup-redaction'; do
    grep -qx "$result" "$out/smoke.log"
done
for stage in settings profile addons details diagnostics stats languages; do
    test -s "$out/smoke-$stage.png" || { echo "FAIL missing screenshot $stage"; exit 1; }
done
for result in "PASS english-default" "PASS stats " "PASS gesture-handlers" "PASS error-codes" "MKV "; do
    grep -q "^$result" "$out/smoke.log"
done
grep -qx 'PASS seek' "$out/smoke.log"
grep -qx 'PASS wrong-pin-rejected' "$out/smoke.log"
sleep 3
xcrun simctl terminate "$device" "$app"
run_phase restore 'PASS playback' -check-resume
grep -qx 'PASS preference-restore' "$out/restore.log"
xcrun simctl io "$device" screenshot "$out/restore-advanced.png"
awk '/^SAVED /{s=$2} /^RESTORED /{r=$2} END{exit !(s>=65000 && s==r)}' \
    "$out/smoke.log" "$out/restore.log" || { echo 'FAIL persisted position'; exit 1; }
echo "PASS synthetic flow and restored playback. Inspect screenshots in $out"
xcrun simctl shutdown "$device"
