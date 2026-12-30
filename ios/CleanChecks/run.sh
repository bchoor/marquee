#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
device=$(cat device)
status=0
xcodebuild -project Touch.xcodeproj -scheme Touch -destination "platform=iOS Simulator,id=$device" -derivedDataPath "$PWD/UI" -parallel-testing-enabled NO -resultBundlePath "$PWD/Normal.xcresult" test >normal.log 2>&1 || status=$?
xcrun xcresulttool export attachments --path Normal.xcresult --output-path attachments >export.log
tail -12 normal.log
exit "$status"
