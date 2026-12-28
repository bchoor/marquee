# Marquee simulator fixture

This branch is disposable. Do not merge it or use it for device builds.
It starts at 5d85c741e72f25fe15838deaf688e08ddcd58e34. API requests receive
in-memory JSON, approval is automatic and the native player opens a bundled
silent pattern. No account, website, external stream or server is needed.
This checks the UI, decoding, local storage and playback under simulated
conditions. It cannot establish real service compatibility or device readiness.

## Build and launch

Run from the checkout root on a Mac with Xcode. Use the exact identifiers
for an installed iPhone model and available iOS runtime from the first two
commands. The example assumes iPhone 18 Pro and iOS 27.3 are installed.

```sh
xcrun simctl list devicetypes
xcrun simctl list runtimes
TYPE=com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro
RUNTIME=com.apple.CoreSimulator.SimRuntime.iOS-27-3
DIR=$(mktemp -d)
UDID=$(xcrun simctl create MarqueeSmoke "$TYPE" "$RUNTIME")
echo "$UDID $DIR"
APP=dev.icaruslab.MarqueePhone
PRODUCT="$DIR/Build/Products/Debug-iphonesimulator/Marquee.app"
xcodebuild -project ios/Marquee.xcodeproj -scheme Marquee -configuration Debug \
  -sdk iphonesimulator -destination "platform=iOS Simulator,id=$UDID" \
  -derivedDataPath "$DIR" CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO \
  CODE_SIGN_IDENTITY= build > "$DIR/build.log" 2>&1 &&
  test -s "$PRODUCT/signal.mp4" &&
  xcrun simctl bootstatus "$UDID" -b &&
  xcrun simctl install "$UDID" "$PRODUCT" &&
  xcrun simctl launch --console "$UDID" "$APP"
```

Stop if the command fails. Inspect the build log and preserve the first error.
Open Simulator and select the new MarqueeSmoke device for manual checks.
Capture each stage with `xcrun simctl io "$UDID" screenshot "$DIR/stage.png"`,
changing the filename each time. Record the runtime, git revision and launch PID.

## Keychain diagnosis

Keep the console open. Use another terminal with the printed UDID and DIR
and the same APP variable for captures and relaunches. Record only the
Smoke Keychain lines. A fresh empty Keychain should return -25300. If read
returns -34018 (missing entitlement), record the alert and terminate the
app. For this case only, add the following argument on every launch

```sh
xcrun simctl terminate "$UDID" "$APP"
xcrun simctl launch --console "$UDID" "$APP" -synthetic-store
```

Confirm syntheticStore=true on the affected operations. This permits only
fixture data in simulator preferences when Keychain reports missing entitlement.
Live channel input is disabled. Report such a run as simulated persistence.
It does not verify Keychain. Other errors remain visible and require diagnosis.
Never change signing or add an entitlement to reproduce this check.

## Checks

1. Confirm “Simulator • synthetic data only” with no storage error. Stop if absent.
2. Tap Connect. Expect TEST-1234, then Guest and locked Studio after about eight seconds.
3. Select Studio. Enter 0000 and expect an error without leaving the picker.
   Reopen Studio and enter 1234. Expect Home.
4. Look for Continue Watching, Popular Movies and Samples. Profile shows Studio
   and Lab without Off. My List contains Signal. Leave Live TV empty.
5. Search for Signal with that capitalization. Open the result. Expect
   “Resume at 1 min” and a Lab · Pattern source.
6. Tap the source. Confirm motion near 60 seconds and at least five seconds
   of advancement. Pause, seek to 75 seconds, resume for a few seconds and
   close before completion. Record the exit position. Capture controls twice
   or use `xcrun simctl io "$UDID" recordVideo "$DIR/play.mov"` and Ctrl-C.
7. Wait for storage, then relaunch using the commands below. Expect Home
   without a PIN, Signal in My List and playback within five seconds of exit.
8. Disconnect in Profile and confirm. Relaunch again and expect onboarding.

```sh
xcrun simctl terminate "$UDID" "$APP" && xcrun simctl launch --console "$UDID" "$APP"
```

When finished, run `xcrun simctl shutdown "$UDID"`. Report skipped steps separately.

## Media provenance

The only media added is a generated moving test pattern. No input files
or audio were used. To reproduce it in a temporary directory with FFmpeg run

```sh
ffmpeg -f lavfi -i testsrc=size=480x270:rate=15 -t 100 -c:v libx264 \
  -threads 3 -preset ultrafast -crf 26 -g 15 -pix_fmt yuv420p -movflags +faststart signal.mp4
```
