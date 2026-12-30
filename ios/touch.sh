#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
bash ios/fixture.sh
out=$(mktemp -d)
echo "Evidence $out"
git rev-parse HEAD | tee "$out/revision"
device=$(xcrun simctl create MarqueeLive "${TYPE:-com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro}" "${RUNTIME:-com.apple.CoreSimulator.SimRuntime.iOS-27-3}")
echo "$device" | tee "$out/device"
trap 'xcrun simctl shutdown "$device" || true' EXIT
xcrun simctl bootstatus "$device" -b
status=0
xcodebuild test -project ios/Marquee.xcodeproj -scheme Landscape \
  -only-testing:Rotate/TouchTests \
  -configuration Debug -destination "platform=iOS Simulator,id=$device" \
  -parallel-testing-enabled NO -derivedDataPath "$out/DerivedData" \
  -resultBundlePath "$out/Touch.xcresult" SWIFT_ACTIVE_COMPILATION_CONDITIONS=DEBUG \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= \
  >"$out/test.log" 2>&1 || status=$?
grep 'TOUCH ' "$out/test.log" || true
if [[ -d "$out/Touch.xcresult" ]]; then
    xcrun xcresulttool export attachments --path "$out/Touch.xcresult" --output-path "$out/attachments" \
        || echo "Open Touch.xcresult in Xcode to review attachments."
    xcrun xcresulttool get test-results summary --path "$out/Touch.xcresult" >"$out/summary.json"
else
    tail -50 "$out/test.log"
    exit 1
fi
if ((status != 0)); then tail -50 "$out/test.log"; exit "$status"; fi
python3 - "$out/summary.json" <<'PY'
import json, sys
result = json.load(open(sys.argv[1]))
if result.get("passedTests") != 2 or result.get("totalTestCount") != 2 or result.get("failedTests") != 0:
    raise SystemExit("FAIL expected two passing player checks")
PY
echo "PASS player interaction. Review Touch.xcresult and screenshots in $out."
