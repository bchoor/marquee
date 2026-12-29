#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
echo "Evidence $out"
git rev-parse HEAD | tee "$out/revision"
build() {
  xcodebuild -project ios/Marquee.xcodeproj -scheme Marquee -configuration Debug \
    -sdk "$1" -destination "$2" -derivedDataPath "$out" \
    CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= build \
    >"$out/$1.log" 2>&1 || { tail -50 "$out/$1.log"; exit 1; }
  du -sk "$out/Build/Products/Debug-$1/Marquee.app" | tee -a "$out/sizes"
}
build iphonesimulator 'generic/platform=iOS Simulator'
build iphoneos 'generic/platform=iOS'
device=$(xcrun simctl create EngineLab "${TYPE:-com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro}" "${RUNTIME:-com.apple.CoreSimulator.SimRuntime.iOS-27-3}")
echo "$device" | tee "$out/device"
app=dev.icaruslab.MarqueeEngineProbe
xcrun simctl bootstatus "$device" -b
xcrun simctl install "$device" "$out/Build/Products/Debug-iphonesimulator/Marquee.app"
docs="$(xcrun simctl get_app_container "$device" "$app" data)/Documents"
xcrun simctl launch "$device" "$app" -engine-smoke -await-screenshot
deadline=$((SECONDS + 210))
while ((SECONDS < deadline)); do
  sleep 0.4
  test -s "$docs/engine.log" || continue
  cp "$docs/engine.log" "$out/engine.log"
  if grep -q '^FAIL' "$out/engine.log"; then break; fi
  stage=$(awk '/^STAGE /{s=$2} END{print s}' "$out/engine.log")
  if [[ -n "$stage" && ! -f "$out/$stage.png" ]]; then
    case "$stage" in mp4|m3u8|mkv) ;; *) echo "FAIL unknown stage"; exit 1;; esac
    sleep 0.3
    xcrun simctl io "$device" screenshot "$out/$stage.png"
    test -s "$out/$stage.png" || { echo "FAIL empty screenshot $stage"; exit 1; }
    touch "$docs/$stage.captured"
  fi
  if grep -qx 'PASS engine' "$out/engine.log"; then
    cat "$out/engine.log"
    for format in mp4 m3u8 mkv; do
      grep -qx "CAPTURED $format" "$out/engine.log"
      grep -q "^PASS $format " "$out/engine.log"
      test -s "$out/$format.png"
    done
    xcrun simctl shutdown "$device"
    exit 0
  fi
done
cat "$out/engine.log" || true
xcrun simctl io "$device" screenshot "$out/failure.png"
exit 1
