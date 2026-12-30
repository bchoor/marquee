#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
echo "Evidence $out"
git rev-parse HEAD | tee "$out/revision"
swiftc_host() { xcrun --sdk macosx swiftc "$@"; }
if [[ $(uname -s) == Linux ]]; then
    printf 'module zlib [system] { header "/usr/include/zlib.h" link "z" export * }\n' >"$out/module.modulemap"
    swiftc_host() { swiftc -module-cache-path "$out/ModuleCache" -I "$out" "$@"; }
fi
swiftc_host ios/Marquee/LiveData.swift ios/LiveChecks/LiveChecks.swift -lz -o "$out/LiveChecks"
"$out/LiveChecks" | tee "$out/checks.log"
swiftc_host ios/Marquee/LiveData.swift ios/LiveChecks/Transport.swift -lz -o "$out/Transport"
python3 ios/LiveChecks/loopback.py "$out/Transport" | tee "$out/transport.log"
if [[ "${HOST_ONLY:-0}" == 1 ]]; then
    echo "PASS host checks only. Simulator checks skipped."
    exit 0
fi
device=$(xcrun simctl create MarqueeLive "${TYPE:-com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro}" "${RUNTIME:-com.apple.CoreSimulator.SimRuntime.iOS-27-3}")
echo "$device" | tee "$out/device"
xcrun simctl bootstatus "$device" -b
status=0
xcodebuild test -project ios/Marquee.xcodeproj -scheme Landscape \
  -only-testing:Rotate/LiveTests/testGuide \
  -configuration Debug -destination "platform=iOS Simulator,id=$device" \
  -parallel-testing-enabled NO -derivedDataPath "$out/DerivedData" \
  -resultBundlePath "$out/Live.xcresult" SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= \
  >"$out/test.log" 2>&1 || status=$?
grep 'LIVE ' "$out/test.log" || true
if [[ -d "$out/Live.xcresult" ]]; then
    xcrun xcresulttool export attachments --path "$out/Live.xcresult" --output-path "$out/attachments" \
        || echo "Open Live.xcresult in Xcode to review attachments."
    xcrun xcresulttool get test-results summary --path "$out/Live.xcresult" >"$out/summary.json"
else
    tail -50 "$out/test.log"
    exit 1
fi
if ((status != 0)); then tail -50 "$out/test.log"; exit "$status"; fi
python3 - "$out/summary.json" <<'PY'
import json, sys
result = json.load(open(sys.argv[1]))
if result.get("passedTests") != 1 or result.get("totalTestCount") != 1 or result.get("failedTests") != 0:
    raise SystemExit("FAIL expected exactly one passing Live TV check")
PY
echo "PASS Live TV guide and playback. Review Live.xcresult and screenshots in $out."
xcrun simctl shutdown "$device"
