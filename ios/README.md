# Marquee for iPhone and iPad

A SwiftUI and MPVKit client for iOS 16 and later. The Android TV app remains in `../app/`. The two projects build independently.

## Run on a phone

1. Open `Marquee.xcodeproj` with Xcode 16 or later on a Mac. In Xcode settings add your Apple Account.
2. Choose the Marquee target and select your personal team under Signing & Capabilities. Keep automatic signing checked. Change the bundle identifier to a unique value if Xcode requests it.
3. Connect the iPhone, trust the Mac and select the phone as the run destination. Enable Developer Mode if prompted. Press Run.

A personal team installs a temporary development build. TestFlight distribution requires Apple Developer Program membership, an App Store Connect record and a signed archive. The iOS workflow compiles for the simulator without credentials. It does not distribute an app.

## Connect

Choose either service on first launch. In Settings → Profile, Switch or add
account opens the same chooser. Each service has one separate local Keychain
snapshot. Open a saved profile without reauthorizing. Disconnect removes only
the selected service’s snapshot including local edits. It leaves the remote
account and the other service intact. The active service name and playback
preferences are device settings shared across profiles.

### Stremio

Tap Connect Stremio. Approve the displayed code yourself at link.stremio.com,
then return to Marquee. Never send the code, password or session key to anyone.
The app imports the main profile’s HTTPS add-ons, movie/series list and watch
positions. It does not retain the account session key, write changes back or
switch premium subprofiles. To revoke a linked session use the service’s account
controls. Linking an account does not validate media compatibility or access.

### Nuvio

Tap **Connect Nuvio**, open the approval link and confirm the code on the account website. Return to Marquee and choose a profile. Locked profiles require their PIN. The app imports the profile's enabled add-ons, library and watch positions. Only connect profiles you want to keep on this phone. A profile PIN is checked at import. It does not lock the saved copy on subsequent launches.

The copy lives in the device Keychain. Changes to My List, channels and playback position stay local. Disconnecting removes the copy. Reconnecting imports a new snapshot. The app has no dependency on a private network unless an add-on or stream requires one.

Home loads movie and series metadata and catalogs without required filters. Search and episode information use public metadata. Playback accepts direct HTTPS URLs for libmpv. Live TV accepts individual channel URLs. The TV audio converter, advanced playback features, automatic failover, account write-back and companion server integration are not included.

## Build check

From this directory on macOS run

```sh
xcodebuild -project Marquee.xcodeproj -scheme Marquee \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO build
```

## Playback

Tap a source to play full screen. Rotate the phone for landscape, tap the
video to reveal controls and use the corner arrows to switch between fit
and fill. On finite media drag the timeline or jump ten seconds. The track
menu appears when the asset offers alternate audio or embedded subtitles.
External subtitle URLs and general custom HTTP headers are unsupported.

Refresh in Sources requests new links, while Retry opens the same link again.
Lookup HTTP errors apply to the add-on request. Playback errors report libmpv codes when available. For access errors
refresh the list and check the account. For format or decoder errors try a
different encode such as H.264 with AAC in MP4. Filename hints are estimates.
An HTTPS address alone does not establish container or codec compatibility.

For troubleshooting record the stage, numeric error, format hint, header
warning and whether another source works. Keep private addresses, stream
links, header values and account information out of reports.

## Player options

MPVKit 1.1.1 is pinned by revision. Swift Package Manager downloads compiled
libmpv, FFmpeg and renderer dependencies during the build. Review the package
licenses and redistribution obligations before distribution. The app uses one
engine for direct playback, including Matroska. There is no conversion or PiP.
Drag anywhere along the timeline to move relative to the current time. Moving
above the track keeps the drag active. Double tap either half to skip ten
seconds, or hold while playing for temporary double speed. Buttons and the
speed menu are accessible without gestures.

Use Audio to select a track or return to automatic language selection. The
app prefers English audio. Automatic captions prefer forced English on
English audio and full English for other audio or closed captioning. Manual
language choices and Off are device preferences across titles. Stats for
Nerds is the bar chart in the player toolbar and is also on the error screen.
The resolution is decoded frame size. The frame rate and estimated bitrate
describe the video track. Missing measurements remain unknown.

## Lookup results

Settings includes Profile, Add-ons, Sources and Playback. Expand the lookup
summary for diagnostics. Cards show the supplied filename or display name
when safe, declared media attributes and estimated bitrate when calculable.

Use Sources in Settings for starting filters and sort order. Tap Filters
on a title for provider, edition, source, resolution, picture and sound.
Within each group any selected value matches. Each active group must match.
Tap a token again to remove it. All clears the title filters. Episodes share
the series selection within one profile. When a saved selection matches
nothing on opening a title, all its sources appear. Unknown sizes sort last.

Settings → Add-ons lists declared resources separately from the latest title
result. Stream lookup checks the resource, type and ID prefix first. Skipped
means not applicable. No matches means a supported request returned no rows.
Manifest failures and failed stream requests have separate diagnostics.
