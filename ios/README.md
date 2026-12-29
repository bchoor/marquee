**Engine experiment only. Follow [ENGINE.md](ENGINE.md). The following notes describe the base app.**

# Marquee simulator fixture

This branch is disposable. Do not merge it or use it for device builds.
It starts at 5d85c741e72f25fe15838deaf688e08ddcd58e34. API requests receive
in-memory JSON, approval is automatic and the native player opens a bundled
silent pattern. No account or external stream is needed. See VERIFY.md for the loopback fixture.
This checks the UI, decoding, local storage and playback under simulated
conditions. It cannot establish real service compatibility or device readiness.

## Automated native run

From the repo root run `bash ios/smoke.sh`. Override TYPE and RUNTIME as
environment variables if needed (see below). The runner creates a fresh
simulator, builds Debug with DEBUG defined and launches with -run-smoke
and -synthetic-store. The latter only takes effect on missing entitlement.
It prints the evidence directory containing the revision, device, build log,
PIDs, stage screenshots, smoke.log and restore.log. A failed run leaves the
device available for inspection. A successful run shuts it down.

The driver advances SwiftUI state directly. It checks the activation response,
profile lock, incorrect PIN rejection through the API, correct PIN import,
enabled source, library, catalog, search response, detail presentation and
stream resolution. AVPlayer must start near the expected offset and advance
at least five seconds. Dismissal must save progress. A second process with
-check-resume must restore the same position and play again. A failure or
90-second phase timeout exits nonzero. Inspect the screenshots separately
for rendering and visible motion. The driver also checks mixed valid and invalid rows, header hints, error
classification, alternate audio and subtitle selection, and seeking to 83 seconds.
Keyboard, gestures, rotation, track menus and disconnect require manual checks. A log containing
syntheticStore=true cannot establish working Keychain persistence.

## Manual build and launch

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

Generated test pattern with two silent audio tracks and a caption. To recreate it run

```sh
printf '1\n00:00:00,000 --> 00:01:40,000\nSignal • Caption check\n' > tracks.srt
ffmpeg -f lavfi -i testsrc=size=480x270:rate=15 -t 100 -c:v libx264 \
  -threads 3 -preset ultrafast -crf 26 -g 15 -pix_fmt yuv420p pattern.mp4
ffmpeg -i pattern.mp4 -f lavfi -t 100 -i anullsrc=r=44100:cl=stereo -i tracks.srt \
  -map 0:v -map 1:a -map 1:a -map 2:s -metadata:s:a:0 language=eng \
  -metadata:s:a:1 language=fra -metadata:s:s:0 language=eng -c:v copy \
  -c:a aac -c:s mov_text -movflags +faststart signal.mp4
```

## Apple player and gesture pass

The fixture now uses a Matroska copy of the generated pattern and plays
the local remux. After the generation commands above, run in the same folder

```sh
ffmpeg -i signal.mp4 -map 0:v -map 0:a:1 -map 0:a:0 -map 0:s -c copy -c:s srt \
  -disposition:a:0 default -disposition:a:1 0 signal.mkv
ffmpeg -i signal.mkv -map 0 -c copy -c:s mov_text -movflags +faststart remux.mp4
```

Bundle remux.mp4 as signal.mp4 and signal.mkv alongside it. The MKV line
records a local playback probe, which may fail even on an overall pass.
The numeric error check separately injects a known error chain. Look for
English audio despite a French default, manual French and English captions,
Off, track persistence, stats, Apple to Marquee and back, and the 83 second
seek. Inspect the captured stages. The driver calls gesture handlers directly.
Check actual finger input, native scrubbing, VoiceOver, rotation and Picture
in Picture manually on a supported device.
