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
    if [[ "${LANDSCAPE:-0}" != 1 ]]; then
        xcrun simctl launch "$device" "$app" -synthetic-store -run-smoke -await-screenshot "$@" | tee "$out/$phase.pid"
    fi
    deadline=$((SECONDS + 420))
    while (( SECONDS < deadline )); do
        sleep 0.4
        if [[ -n "${runner:-}" ]]; then
            if ! kill -0 "$runner" 2>/dev/null; then
                tail -50 "$out/rotation.log"
                break
            fi
            if [[ ! -f "$docs/$phase.log" ]]; then
                # Xcode may reinstall the fixture before the first test launch.
                docs="$(xcrun simctl get_app_container "$device" "$app" data 2>/dev/null || true)/Documents"
            fi
        fi
        test -f "$docs/$phase.log" || continue
        cp "$docs/$phase.log" "$log"
        if grep -q '^FAIL ' "$log"; then break; fi
        stage=$(awk '/^STAGE /{s=$2} END{print s}' "$log")
        if [[ -n "$stage" && ! -f "$docs/$phase-$stage.captured" ]]; then
            [[ "$stage" =~ ^[a-z-]+$ ]] || { echo "FAIL invalid stage"; exit 1; }
            sleep 0.65
            image="$out/$phase-$stage.png"
            xcrun simctl io "$device" screenshot "$image"
            test -s "$image" || { echo "FAIL empty screenshot $phase-$stage"; exit 1; }
            touch "$docs/$phase-$stage.captured"
        fi
        if grep -q "^$finish" "$log"; then
            cat "$log"
            case "$phase" in
                smoke) required="onboarding activation profiles home settings profile addons search details diagnostics filters hls retry playing languages stats marquee seek" ;;
                restore) required="home details diagnostics playing apple-resumed" ;;
                link) required="chooser provider-code provider-rejected provider-retry linked-home" ;;
                reopen) required="linked-home chooser" ;;
            esac
            for screen in $required; do
                if ! grep -qx "CAPTURED $screen" "$log" || [[ ! -s "$out/$phase-$screen.png" ]]; then
                    echo "FAIL missing receipt $phase-$screen"; exit 1
                fi
            done
            grep -q '^KEYCHAIN read OSStatus=' "$log"
            if [[ "${LANDSCAPE:-0}" == 1 ]]; then
                grep -q '^WIDE launch ' "$log" || { echo "FAIL missing landscape evidence"; exit 1; }
                if [[ "$phase" == smoke ]]; then
                    for screen in onboarding home search settings details filters stats; do
                        grep -q "^WIDE $screen " "$log" || { echo "FAIL missing landscape $screen"; exit 1; }
                    done
                fi
            fi
            if [[ "$phase" == link || "$phase" == reopen ]]; then return 0; fi
            grep -qx 'PASS profile-library-catalog' "$log"
            grep -qx 'PASS search-response' "$log"
            grep -qx 'PASS mixed-sources-and-errors' "$log"
            grep -qx "DISPATCH total=9/9" "$log"
            grep -qx "PASS dispatch 0 excluded requests" "$log"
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
export SIMCTL_CHILD_SMOKE_LANDSCAPE="${LANDSCAPE:-0}"
if [[ "${LANDSCAPE:-0}" == 1 ]]; then
    TEST_RUNNER_SMOKE_PORT="$SIMCTL_CHILD_SMOKE_PORT" xcodebuild test \
      -project ios/Marquee.xcodeproj -scheme Landscape -only-testing:Rotate/Rotate/testLandscape -configuration Debug \
      -destination "platform=iOS Simulator,id=$device" -parallel-testing-enabled NO \
      -derivedDataPath "$out" SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG \
      CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= \
      >"$out/rotation.log" 2>&1 &
    runner=$!
    trap 'kill "$runner" "$service" 2>/dev/null || true' EXIT
fi
run_phase smoke 'SAVED '
for result in "PASS dispatch 0 excluded requests" "PASS hls" 'PASS retry-error' 'PASS lookup-redaction'; do
    grep -qx "$result" "$out/smoke.log"
done
for stage in filters settings profile addons details diagnostics stats languages; do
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
grep -qx "PASS source-filters" "$out/smoke.log"
grep -qx "PASS filter-restore" "$out/restore.log"
grep -qx 'PASS preference-restore' "$out/restore.log"
xcrun simctl io "$device" screenshot "$out/restore-advanced.png"
awk '/^SAVED /{s=$2} /^RESTORED /{r=$2} END{exit !(s>=65000 && s==r)}' \
    "$out/smoke.log" "$out/restore.log" || { echo 'FAIL persisted position'; exit 1; }
xcrun simctl terminate "$device" "$app"
run_phase link 'PASS provider-import' -check-provider
grep -qx 'PASS rejected-link' "$out/link.log"
sleep 2
xcrun simctl terminate "$device" "$app"
run_phase reopen 'PASS isolated-disconnect' -reopen-provider
grep -qx 'PASS provider-restored' "$out/reopen.log"
if grep -Eqi 'sample-session-only|authKey|://|[?]code=' "$out/link.log" "$out/reopen.log" 2>/dev/null; then
    echo "FAIL sensitive output"; exit 1
fi
if [[ -n "${runner:-}" ]]; then
    xcrun simctl terminate "$device" "$app"
    wait "$runner" || { tail -50 "$out/rotation.log"; exit 1; }
    trap 'kill "$service" 2>/dev/null || true' EXIT
fi
echo "PASS synthetic flow and restored playback. Inspect screenshots in $out"
xcrun simctl shutdown "$device"
