# iPhone candidate release check

Keep the current installation until both builds and the native simulator gate pass.
Use a clean checkout of each branch. Record git rev-parse HEAD, Xcode version,
runtime and evidence directory. Run bash ios/smoke.sh on the simulator branch.
Python 3 serves only three generated HLS assets on a temporary loopback port.
No credentials, remote streams, account setup or signing changes are needed.

Use PASS only with the requested evidence. Use FAIL for an observed mismatch,
NOT VERIFIED for missing evidence. The initial status for this new candidate
is NOT VERIFIED on every row. An older passing fixture does not carry over.

| Check | Required evidence |
|---|---|
| Production build | Build the actual ios/marquee scheme for simulator and generic iOS. Both exit zero. |
| Navigation | Review settings, profile and addons captures for profile actions, last lookup status and Playback. No disconnect. |
| Activation and catalog | Confirm activation, profiles, wrong PIN rejected, correct PIN import, Home and search response. |
| Lookup | PASS lookup-redaction covers HTTP 404, malformed JSON shape, empty result, timeout, unsupported scheme, invalid address and concealed sample link. Inspect details and diagnostics captures. |
| Delivery | PASS hls and a moving local pattern. Review retry screenshot after a real local missing-file response. The harness substitutes valid MP4 on retry. |
| Apple | Native controls by default. Verify the scrubber by finger on synthetic media at 20 and 60 seconds. Check full screen, rotation and PiP on a capable device. |
| Marquee | PASS gesture-handlers checks handler inputs, both directions, 2×, release and cancellation at prior rate 1.25×. Check actual double taps, single taps, hold interruption, buttons and slider separately. |
| Audio and captions | English over a French default, manual French, Off and English captions. Confirm selected tracks after relaunch and inspect languages screenshot. Verify forced-only behavior separately on a track with that flag. |
| Stats | Inspect stats image. Expect 480 × 270, avc1 and 15 fps. Check missing counters show Unknown. Compare audio and captions against manual selection. |
| Recovery | PASS media-selection, seek and playback plus equal SAVED and RESTORED positions. Inspect both player modes and restored playback. |
| Matroska | Record MKV log verbatim. Playback of the remux cannot establish MKV playback. Injected numeric errors only check formatting. |
| Accessibility | Repeat on synthetic data with VoiceOver and accessibility text sizes. Confirm read order, no clipped controls, understandable names and usable explicit speed/skip actions. |
| Live service | Separate and optional. User signs in personally to an isolated test profile only if approved. Use a known authorized test source. Record login and media outcomes separately. Never send access links or credentials. |

The automated run exits nonzero on missing checks or required screenshots.
A screenshot file alone cannot certify its contents. For manual checks on a
fresh test simulator launch the installed fixture with -synthetic-store only.
Report stage, expected and actual result, numeric codes and redacted screenshots.
Do not publish screenshots containing private data.

To regenerate the HLS sample from the final synthetic signal.mp4 use

```sh
ffmpeg -i signal.mp4 -t 8 -map 0:v -map 0:a:0 -c copy -f hls -hls_time 4 -hls_playlist_type vod index.m3u8
```

## Universal build and account isolation

Run the following independently on fresh devices. Use device identifiers
from xcrun simctl list devicetypes, never the persistent account simulator.

    bash ios/smoke.sh
    TYPE=com.apple.CoreSimulator.SimDeviceType.iPad-Pro-13-inch-M5 bash ios/smoke.sh
    LANDSCAPE=1 TYPE=com.apple.CoreSimulator.SimDeviceType.iPad-mini-A17-Pro bash ios/smoke.sh

Each phase allows 420 seconds. Inspect home, search, settings, details,
filters, diagnostics, playing, languages, stats and link screenshots. Compare
the tile, badge line, filename and footer to the Android reference in
site/media/sources-filter.mp4 at 8.5 seconds. Check portrait and landscape,
with no clipped names, tab overlap, sideways text or phone letterboxing.
Verify actual taps manually including clear, multiple tokens in one group,
empty results, switch account and cancel. The harness drives view state.

| Check | Expected evidence |
| --- | --- |
| Source presentation | PASS source-filters, size units, missing size, six groups, safe names and multiple resolution tokens |
| Restart | PASS filter-restore, retained sort and per-series selection |
| Linking | PASS rejected-link and PASS provider-import after simulated retry |
| Relaunch and removal | PASS provider-restored and PASS isolated-disconnect with original progress intact |

Keep all four logs. No live account is involved. Real account verification
requires a separate production build with working Keychain and user approval.

The dispatch assertion counts actual mock transport calls. Catalog, metadata,
subtitles, mismatched type, mismatched ID, inherited prefix and malformed
manifest fixtures must receive zero stream calls. Eligible short and object
declarations must issue one call each. Check that skipped, empty and failed
responses remain distinct. The test reports PASS dispatch 0 excluded requests.

Dispatch logs show actual/expected counts from a fresh process, including
the original selection. Counters are never reset between tasks. Each smoke
and restore log must have 12 excluded routes at zero, nine permitted routes
at one each and DISPATCH total=9/9. Eleven exclusions are inapplicable and
one has a malformed manifest. The three positive controls return empty lists.
Only short resource declarations use global type and prefix constraints.
An object needs its own matching type. Omitted or empty object prefixes
allow any ID. Keep DISPATCH lines on failure to distinguish duplicate calls
from an incorrect predicate or missing response.

For landscape use LANDSCAPE=1 and the exact installed TYPE from simctl.
The Landscape scheme uses XCUIDevice to rotate the fresh simulator after
each launch. No host UI automation is needed. The app independently waits
for an active key window and three stable samples with landscape interface
orientation and width greater than height. WIDE lines include point sizes.
The shell requires landscape evidence across all four launches and the
main screens. Retain rotation.log, phase logs, images and the test result
bundle under Logs/Test. On failure report the first XCTest error and last
GEOMETRY line. A portrait app in a wide display cannot satisfy this gate.

## Capture checks

The runner uses -await-screenshot in portrait and landscape. Every stage
waits up to 30 seconds for a phase-specific receipt in the fixture's
Documents folder. The runner writes it only after simctl succeeds and
saves a nonempty PNG. Every required stage needs both a CAPTURED line and
its corresponding image, including restore, link rejection, retry and
reopening. Profile and Add-ons signal their appearance before capture.
Detail rows, diagnostics and filters advance in sequence. Playback pauses
for evidence so a slow capture cannot run past the seek window.

Review the PNG contents separately. An acknowledged file establishes
capture and ordering only. On failure return the last STAGE, CAPTURED,
GEOMETRY and FAIL lines plus the associated screenshot.

## Apple timeline baseline

From the repository root run `bash ios/scrub.sh` on a Mac with Xcode 27.3.
The default is a fresh iPhone 18 Pro simulator on iOS 27.3. Override TYPE
and RUNTIME using installed simctl identifiers. The existing Landscape
scheme hosts the test target. Only AppleTimeline/testContinuousDrag
runs, in portrait. The account flow and landscape test are excluded.

The app loads only the bundled signal.mp4 through the same native
CinemaSurface used by the Apple player. Each arm starts a new process,
seeks once during setup and verifies a paused position of 20% ±0.5 points.
The first drag stays on the track. The second moves diagonally to at least
72 points above its center and outside its bounds. Each is a single press
at 35% of the accessible slider width, ending at 65% after approximately
1.2 seconds of motion. No slider adjustment API or simulated seek is used
for either drag. The test samples the actual player clock 750 ms after
release. If still paused, a separate test button calls play on that player.
The clock must advance at least one second and then another 750 ms while
playing. The test compares both release positions after running both arms.

Acceptance requires each release within six percentage points of 65% and
a difference of at most four percentage points between arms. Those are
test tolerances for track geometry and timing. Report the measured values
even if a requirement fails. Missing or ambiguous native slider accessibility
is an instrumentation failure. Inspect the attached hierarchy before
drawing conclusions about scrubbing. A different endpoint may also reflect
fine scrubbing. This comparison cannot prove subjective feel on hardware
or continuous engagement at every intermediate point.

Keep the revision, test.log, summary.json, Scrub.xcresult and exported
attachments. Inspect prepared, released and resumed images for both arms.
The runner leaves the fresh simulator available on failure. No persistent
simulator, real account, signing configuration or extra media library is used.

## Apple timeline travel experiment

The original test at e28198a failed both absolute endpoint assertions on
the iPhone simulator. The sample was paused at 20.003 s of 100.023 s.
Dragging from 35% to 65% yielded 43.434 s on the track and 43.146 s
ending 72 points above it. Both resumed. The elevation difference was
0.288 s. That pair supports continued engagement in the observed gesture.
It cannot establish a general position mapping. Keep its result separate.

Run `bash ios/travel.sh` from the repository root for the independent
comparison. Use the same Mac, simulator type and runtime as the baseline.
The script creates a fresh simulator and runs only testTravelVersusEndpoint.
For the original absolute gate use `bash ios/scrub.sh` separately.

Each row runs from a fresh launch paused at 20%. Repeat the four rows
with a 120 ms and an 800 ms initial press. Horizontal speed stays at
25 percentage points of the track per second. Release follows 150 ms
at the endpoint. The native player receives one continuous touch.

| Motion | Start | End | Travel | End height |
|---|---:|---:|---:|---|
| Base | 35% | 65% | 30 points | On track |
| Shifted | 50% | 80% | 30 points | On track |
| Short | 50% | 65% | 15 points | On track |
| Above | 35% | 65% | 30 points | At least 72 screen points above center |

Classification uses percentage points of clip duration. Relative-like
requires base and shifted within four points, base at least 7.5 points
ahead of short, and short beyond 23%. Absolute-like requires base and
short within four points, shifted at least 7.5 ahead of base, and all
three within six points of their respective endpoints. Other outcomes
fail as inconclusive. A relative-like result does not imply unit gain.
Above must exceed 30% and land within four points of base in each group.
Each trial must be paused at measurement and resume with two advancing
clock observations. Review failures and individual measurements even if
only one group is conclusive.

Return both SCRUB model lines, individual release and resume times,
test.log and Travel.xcresult. The experiment measures endpoint behavior
under automation. It cannot establish the physical feel, intervening
touch history, or the internal implementation of Apple's recognizer.
