# Single-engine release checks

Use Xcode 27.3 and a clean checkout. All gates start unverified. Record the revision,
Xcode version, runtime and printed evidence directories. Run sequentially on a Mac.
Each command creates a new simulator. No service account or network media is used.
Swift Package Manager needs the pinned package and binary downloads on first build.

    bash ios/smoke.sh
    bash ios/travel.sh
    LANDSCAPE=1 TYPE=com.apple.CoreSimulator.SimDeviceType.iPad-mini-A20-Pro bash ios/smoke.sh

Confirm the iPad identifier with xcrun simctl list devicetypes and substitute the
installed mini identifier if needed. Use the app branch for clean unsigned device
and simulator builds. Never merge this test checkout into production.

| Gate | Required evidence |
|---|---|
| App flow | All four phases exit zero. Inspect Settings, Profile, Add-ons, source filters and cards. Dispatch excludes 12 cases and calls nine eligible paths once each. Check isolated link, relaunch and disconnect. |
| Direct decode | Review hls, mpfour, playing, seek and mpv-resumed images for rendered video. DECODE shows advancing clocks with 480×270 H.264/AAC samples and MKV direct mkv. No conversion. |
| Failure and retry | Missing local file yields a negative libmpv code. The shared Retry handler opens the recovered MP4 fixture on its next attempt. HTTP retry remains untested. |
| Tracks and stats | English initially, switch to French and English captions, Off checked, actual IDs retained after resume. Inspect languages and stats. Expect 15 fps. |
| Interaction | Skip both ways, hold and cancellation restore 1.25×, seek to 72 s and advance. Handler-level tests only. Manually check single tap, double tap, hold, interruption, VoiceOver, fit and fill. |
| Persistence | SAVED equals RESTORED with MKV playback resuming at the saved position. |
| Timeline | Travel.xcresult shows eight coordinate drags with real Play button resumption on the MKV. Compare both dwell groups with the measured Apple fractions 0.434, 0.435, 0.300, 0.431. The fourth drag ends 72 points above the track. Inspect attachments. |
| Hardware | Signed device build and signature check by release operator. With permission play an owned clip via trusted HTTPS and inspect hwdec-current, seek and audio. Require actual VideoToolbox evidence to claim acceleration. Check TLS and remote HLS separately before rollout. |

The test branch changes PlaybackView only to select bundled media and run the
driver. The timeline and engine code are shared with the candidate. The earlier
Apple control experiments remain on their own branches. The absolute test failed,
and the relative experiment on 5066988 passed. No PiP support is claimed.

## Cloud preflight

App candidate 063ca0146b26542b9258946352962805b6dc2649. Linux libmpv 0.40,
null video and audio outputs, stub platform services and test driver. Synthetic
HLS advanced 0.023 → 1.423 s. The missing file returned −13, recovered MP4
advanced 0.023 → 1.423 s, direct MKV advanced 60.023 → 61.29 s and reopened at
74.823 → 76.223 s. Track IDs, speed restoration, skip and seek assertions passed.
This run does not exercise SwiftUI, Xcode, hardware, transport or app storage.

## Live TV release check

Run bash ios/live.sh on a Mac with Xcode 27.3. The host checks use generated
Swift fixtures plus a temporary Python loopback server with a redirect, relative
channel address, compressed XMLTV and a failed refresh. No channel URL is opened
by these checks. The UI run creates a new iPhone simulator, launches a synthetic
library without touching Keychain, and replaces playlist transport with local
responses. Playback maps the selected sample channel to bundled HLS.

Inspect Live.xcresult and the exported screenshots. The guide should initially
direct to Settings. Settings → Live TV should reject a single HLS manifest as a
playlist and accept the synthetic list. Verify current programming, group and
search results, favorites, an advancing HLS clock and visible frames. Relaunch
must retain the favorite. Editing and removing the playlist must leave the
legacy channel visible. Check the original MKV flow separately with bash
ios/smoke.sh. These runs do not verify real feeds or device TLS.

For manual inspection on the new disposable simulator only, launch with
-live-check. Use https://fixture.invalid/lab as the list and
https://fixture.invalid/guide as the XMLTV URL. All other feed addresses fail.
