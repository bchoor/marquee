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

Home loads movie and series metadata and catalogs without required filters. Search and episode information use public metadata. Playback accepts direct HTTPS URLs for libmpv. Live TV supports M3U playlists and direct channels. The TV audio converter, advanced playback features, automatic failover, account write-back and companion server integration are not included.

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

## Live TV

Open Settings → Live TV to add, edit, refresh or remove a named M3U or M3U8
playlist URL. An optional XMLTV URL accepts plain XML or gzip. Use Add direct
channel for a single HLS manifest. Previously saved manual channels stay in
the profile and can be removed by swiping left in Settings.

Open Live TV to filter by group, search channels and programs, star favorites
or play a channel. Current and next listings match tvg-id to XMLTV channel IDs.
Refresh in Settings to update the rolling 24-hour guide. Logo addresses are
parsed without automatically contacting third-party image hosts.

Use authorized feeds over HTTPS. The app uses the system network policy for
playlist and guide imports and refuses HTTPS downgrades. Unencrypted HTTP
channel playback requires a one-time confirmation for each opening. This
does not change add-on source eligibility. Certificate validation stays on.

Imports are URL-based. The app accepts UTF-8 playlists up to 16 MiB and
30,000 channels and guides up to 96 MiB expanded and 100,000 matching
programs. A failed playlist import leaves the previous list intact. If the
same guide fails to refresh, prior listings are retained with a warning.
The account holds a random reference to a protected, backup-excluded local
file. Disconnecting removes that profile's file. No video is downloaded
for offline viewing.

## Media certificate verification

The bundled libmpv TLS backend uses an explicit public trust file for network
playback, including HLS child requests. The playlist importer still uses system
URLSession trust. No device certificates are installed. Local playback needs
no trust file. A missing or altered bundle stops network playback.

MediaRoots.pem is the unmodified 2026-12-03 Mozilla server CA extract (113 roots)
from https://curl.se/ca/cacert.pem under MPL 2.0. The published digest at
https://curl.se/ca/cacert.pem.sha256 matched
e356a5219f234da64b8589947e3a6f1ed9fc0906358c8d354d804bf3c0ff2f12.
The header inside the PEM identifies the upstream certdata digest separately.
Review the upstream extract monthly, before releases and on emergency distrust
notices. Verify the downloaded file with shasum -a 256, review root changes,
then update the file, digest in Playback.swift, NOTICE and this note together.
Rerun the trusted and unrelated root checks. Certificate decisions may differ
from iOS system trust, especially for private authorities.
