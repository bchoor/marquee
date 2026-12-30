#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Run with the clean checkout path. Only a freshly created disposable simulator is used.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
source=$(cd "$1" && pwd)
out=$(mktemp -d)
echo "Evidence $out"
cd "$out"
git -C "$source" rev-parse HEAD | tee revision
git -C "$source" archive HEAD ios | tar xf -
test ! -f ios/Rotate.swift
cp -R ios seed
cp "$here/Seed.swift" seed/Marquee/Marquee.swift
for name in Playback LiveData LiveTV; do echo '// empty' > "seed/Marquee/$name.swift"; done
packages=${PACKAGES:-$out/SourcePackages}
for project in seed ios; do
 xcodebuild -project "$project/Marquee.xcodeproj" -scheme Marquee -configuration Debug -destination 'generic/platform=iOS Simulator' -derivedDataPath "$out/$project-DD" -clonedSourcePackagesDirPath "$packages" build >"$project.log" 2>&1
done
app=ios-DD/Build/Products/Debug-iphonesimulator/Marquee.app
shasum -a 256 "$app/MediaRoots.pem" "$app/Marquee"
device=$(xcrun simctl create MarqueeClean com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro com.apple.CoreSimulator.SimRuntime.iOS-27-3)
echo "$device" >device
trap 'xcrun simctl shutdown "$device" || true' EXIT
xcrun simctl bootstatus "$device" -b >boot
bundle=dev.icaruslab.MarqueePhone
xcrun simctl install "$device" seed-DD/Build/Products/Debug-iphonesimulator/Marquee.app
xcrun simctl launch "$device" "$bundle"
file="$(xcrun simctl get_app_container "$device" "$bundle" data)/Documents/seed-status"
for i in {1..40}; do [[ -f "$file" ]] && break; sleep 1; done
cat "$file" | tee seed-status
test "$(cat "$file")" = 0
xcrun simctl terminate "$device" "$bundle"
xcrun simctl install "$device" "$app"
actual=$(xcrun simctl get_app_container "$device" "$bundle" app)
cmp "$app/Marquee" "$actual/Marquee"
if test -f "$app/Marquee.debug.dylib"; then cmp "$app/Marquee.debug.dylib" "$actual/Marquee.debug.dylib"; fi
cp -R "$here/Touch.xcodeproj" "$here/Touch.swift" .
bash "$here/run.sh"
