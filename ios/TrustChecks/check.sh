#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../.."
out=$(mktemp -d)
echo "Evidence $out"
git rev-parse HEAD | tee "$out/revision"
fixture=43ed1a4c75f0fce65be829f36d8667ba1679f93f
git cat-file -e "$fixture^{commit}" 2>/dev/null || git fetch --depth=1 origin "$fixture"
git archive HEAD ios | tar -x -C "$out"
git archive "$fixture" ios/SampleHLS ios/Marquee/signal.mkv | tar -x -C "$out"
cd "$out"
mv ios/Marquee/signal.mkv ios/SampleHLS/
awk '/BEGIN CERTIFICATE/{on=1} on{print} /END CERTIFICATE/{exit}' ios/Marquee/MediaRoots.pem > ios/SampleHLS/unrelated.pem
python3 ios/TrustChecks/prepare.py
d=$(xcrun simctl create MarqueeTrust com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro com.apple.CoreSimulator.SimRuntime.iOS-27-3)
echo "$d" >device
trap 'xcrun simctl shutdown "$d" || true' EXIT
xcrun simctl bootstatus "$d" -b
xcodebuild -project ios/Marquee.xcodeproj -scheme Marquee -sdk iphonesimulator -destination "platform=iOS Simulator,id=$d" -configuration Debug -derivedDataPath "$PWD/DD" ONLY_ACTIVE_ARCH=YES CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= build >build.log 2>&1
xcrun simctl install "$d" DD/Build/Products/Debug-iphonesimulator/Marquee.app
a=dev.icaruslab.MarqueePhone
docs=$(xcrun simctl get_app_container "$d" "$a" data)/Documents
for mode in trusted negative reopen mkv hls; do
 SIMCTL_CHILD_MEDIA_CHECK=$mode xcrun simctl launch "$d" "$a"
 for n in {1..50}; do
  sleep 1
  if test -f "$docs/receipt" && grep -Eq '^ERROR|^TIME [3-9]\.' "$docs/receipt";then break;fi
 done
 xcrun simctl io "$d" screenshot "$mode.png"
 xcrun simctl terminate "$d" "$a"
 mv "$docs/receipt" "$mode.txt"
 echo "$mode"
 tail -4 "$mode.txt"
done
for mode in trusted reopen mkv hls; do
  format=hls
  if [[ "$mode" == mkv ]]; then format=mkv; fi
  awk -v fmt="$format" '$1=="TIME" && $3==fmt {if(!n++) first=$2; last=$2} END{exit !(n>=2 && last-first>1)}' "$mode.txt"
  test -s "$mode.png"
done
grep -q '^ERROR -13 .*certificate' negative.txt
if grep -q '^TIME' negative.txt; then exit 1; fi
echo "PASS verified HLS, rejected unrelated root, relaunch, local MKV and HLS"
