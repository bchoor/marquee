#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
echo "Evidence $out"
git rev-parse HEAD | tee "$out/revision"
device=$(xcrun simctl create MarqueeTravel "${TYPE:-com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro}" "${RUNTIME:-com.apple.CoreSimulator.SimRuntime.iOS-27-3}")
echo "$device" | tee "$out/device"
xcrun simctl bootstatus "$device" -b
status=0
xcodebuild test -project ios/Marquee.xcodeproj -scheme Landscape \
  -only-testing:Rotate/AppleTimeline/testTravelVersusEndpoint \
  -configuration Debug -destination "platform=iOS Simulator,id=$device" \
  -parallel-testing-enabled NO -derivedDataPath "$out/DerivedData" \
  -resultBundlePath "$out/Travel.xcresult" SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= \
  >"$out/test.log" 2>&1 || status=$?
grep 'SCRUB ' "$out/test.log" || true
if [[ -d "$out/Travel.xcresult" ]]; then
    xcrun xcresulttool export attachments --path "$out/Travel.xcresult" --output-path "$out/attachments" \
        || echo "Open Travel.xcresult in Xcode to review attachments."
    xcrun xcresulttool get test-results summary --path "$out/Travel.xcresult" >"$out/summary.json"
else
    tail -50 "$out/test.log"
    exit 1
fi
if ((status != 0)); then tail -50 "$out/test.log"; exit "$status"; fi
python3 - "$out/summary.json" <<'PY'
import json, sys
result = json.load(open(sys.argv[1]))
if result.get("passedTests") != 1 or result.get("totalTestCount") != 1 or result.get("failedTests") != 0:
    raise SystemExit("FAIL expected exactly one passing timeline comparison")
PY
echo "PASS motion classification only. Original absolute gate unchanged. Review Travel.xcresult and screenshots in $out."
xcrun simctl shutdown "$device"
