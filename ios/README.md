# Marquee for iPhone

A SwiftUI and AVPlayer client for iOS 16 and later. The Android TV app remains in `../app/`. The two projects build independently.

## Run on a phone

1. Open `Marquee.xcodeproj` with Xcode 16 or later on a Mac. In Xcode settings add your Apple Account.
2. Choose the Marquee target and select your personal team under Signing & Capabilities. Keep automatic signing checked. Change the bundle identifier to a unique value if Xcode requests it.
3. Connect the iPhone, trust the Mac and select the phone as the run destination. Enable Developer Mode if prompted. Press Run.

A personal team installs a temporary development build. TestFlight distribution requires Apple Developer Program membership, an App Store Connect record and a signed archive. The iOS workflow compiles for the simulator without credentials. It does not distribute an app.

## Connect

Tap **Connect Nuvio**, open the approval link and confirm the code on the account website. Return to Marquee and choose a profile. Locked profiles require their PIN. The app imports the profile's enabled add-ons, library and watch positions. Only connect profiles you want to keep on this phone. A profile PIN is checked at import. It does not lock the saved copy on subsequent launches.

The copy lives in the device Keychain. Changes to My List, channels and playback position stay local. Disconnecting removes the copy. Reconnecting imports a new snapshot. The app has no dependency on a private network unless an add-on or stream requires one.

Home loads movie and series metadata and catalogs without required filters. Search and episode information use public metadata. Playback accepts direct HTTPS URLs supported by AVPlayer. Live TV accepts individual channel URLs. The TV audio converter, advanced playback features, automatic failover, account write-back and companion server integration are not included.

## Build check

From this directory on macOS run

```sh
xcodebuild -project Marquee.xcodeproj -scheme Marquee \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO build
```
