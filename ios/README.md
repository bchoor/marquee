# Marquee for iPhone and iPad

A native SwiftUI app for iOS 26 and iPadOS 26. The Android TV app is in `../app/`. The two build on their own and share the look: the same colors, cards, source lines and picture and sound labels.

## Run on a device

1. Open `Marquee.xcodeproj` with Xcode 26 or later. Add your Apple Account in Xcode's settings.
2. Pick the Marquee target and your team under Signing & Capabilities. Change the bundle identifier if Xcode asks.
3. Connect the device, turn on Developer Mode if asked, and press Run.

A free personal team signs a build for 7 days. A paid team signs one for about a year.

## Build check

```sh
xcodebuild -project Marquee.xcodeproj -scheme Marquee \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  CODE_SIGN_IDENTITY=- build
```

`CODE_SIGNING_ALLOWED=NO` also compiles, but that app can't read the keychain, so it can't open an account.

Debug builds open on a stand-in add-on when launched with `-standIn https://localhost:PORT/manifest.json` and no account is saved.

## Accounts

Connect Stremio or Nuvio on first launch and approve the code shown on the service's own site. Settings, Switch or add an account opens the same screen. The app imports the add-ons once, and keeps them, the list and the watch positions in the device keychain.

- My List, watched marks and the place in each title go back to the account, and to Trakt when it is connected in Settings.
- Changes made offline wait on the device and are sent when the app next opens or returns to the front.
- Changes made on another device show up when the app opens or comes back after a minute or more.
- Trakt needs the client ID of your own Trakt app: typed in Settings, or built in with the `MARQUEE_TRAKT_ID` build setting.
- Disconnect removes the copy on this device and leaves the account alone.
- An account with several profiles asks who is watching at sign-in. The name at the top of Home, or of the sidebar on iPad, switches later. Add-ons, My List, places, marks and the Trakt sign-in belong to the profile.
- A profile PIN is checked when the profile is opened, not on every launch.

## Screens

- iPhone: tabs for Home, Discover, Downloads and Search. iPad: a sidebar, and a title's sources sit beside it.
- Links open screens: `marquee://home`, `discover`, `downloads`, `live`, `search` and `title/<type>/<id>`.

## Which source comes first

`Ranking.swift` scores each source for the device in hand. Sources in your audio language come first, then the ones that are ready to play, then the score. The score weighs how sharp the picture is on this screen, how heavy it is, and whether the device decodes it.

`Sift.swift` is the sources filter: search words and one token per group, as on the TV, plus whether a source plays at once. Any tick in a group will do, and every group with ticks has to agree. It looks at all sources and keeps the ranking's order.

- To watch: up to 12 Mbps counts on Wi-Fi, 5 on cellular.
- To keep: gigabytes an hour, from 0.35 to 3. Episodes and movies each have their own, set in Storage, and one download can have another. On iPhone episodes start at 0.7 and movies at 1.2. A file whose length isn't known never counts as small, and a finished download is measured against the size again.
- The best few show first. Everything lists the rest, grouped by why they were left out.

Your language is the one set in Settings, Languages, or else the device's. What a source speaks comes from the add-on's own text (flags and lists of languages), never from a title or a file name. A file's real tracks are read when it opens, and remembered. If your language isn't among them, the player moves on before any sound is heard, up to four sources. When none has it, the player goes back to the best one and says so. Downloads follow the same rule. A source you pick by hand always plays.

If a source never shows a picture, the player tries the next best one, up to four in all.

## Downloads

- Files come through the system's background transfers, so they go on with the app closed. A source that sends any part that is asked for is taken in pieces (`Parts.swift`), so a pause or a lost connection keeps what is here. Any other comes in one go.
- Storage sets the limit, when watched and unwatched copies go, and how many next episodes to keep ready.
- When space runs out, watched copies go first, then the oldest. Copies marked Keep and the one playing stay.
- Files are left out of device backups.

The sheet has the size, the file it is made from and what will happen to it. Another file is picked from the same list the title page has.

A download can be watched while it comes:

- The player reads the pieces that are here and waits for the ones that aren't. The download follows the picture: after a jump, that part comes first.
- It starts once enough is here to play to the end at the current pace. Start now skips that.
- A source that can't send parts is streamed from the same link instead, while the download goes on.
- A file waiting to be made smaller plays whole. Shrinking goes on afterwards.

The system's live view shows downloads and shrinking on the Lock Screen and in the Dynamic Island (`WorkCard` in `Shrinking.swift`). Stop ends the view. Downloads go on without it, and shrinking goes on when the app is next opened.

When a file is over the size, `Shrinker.swift` turns the download into HEVC on the video chip, 1080p or 720p when there are few bits to go round, turns heavy sound into AAC, and keeps subtitles as they are. The original goes once the small copy is done.

- One copy is shrunk at a time. A pause or closing the app starts that copy over.
- With less than 20% battery, or in Low Power Mode, it waits for a charger.
- The app asks the system to go on in the background. If refused, it works only while the app is open.
- A file it can't convert is kept as it came.

## Player

MPVKit 1.1.1 is pinned by revision. Swift Package Manager downloads libmpv, FFmpeg and renderer libraries during the build. Review their licenses before distributing the app.

- Drag the timeline, double tap a side to skip ten seconds, or hold for double speed.
- Audio starts in your language. Forced subtitles go with it, and full subtitles show when the audio is another language. A track picked in the player holds for that film or show.
- The video plays at the top with the title's page below: its sources, and its episodes or similar titles. Under a live channel are the others of its group.
- On iPhone, turning the phone fills the screen and turning it back returns. The full screen button does the same by hand. On iPad the button does it.
- A source picked under the video goes on from the same moment.
- Dragging shows a picture of that moment. A second, silent player makes it from key frames, opened at the first drag. On cellular only a downloaded copy has pictures.
- Picture in Picture hands the same file, still compressed, to the system's floating window (`Floating.swift`). The player keeps the sound and the clock. It takes H.264, HEVC and, where the chip decodes it, AV1. Subtitles don't show in the window.
- AirPlay carries the sound. For the picture, use Screen Mirroring.

## Live TV

Open Settings → Live TV to add, edit, refresh or remove a named M3U or M3U8
playlist URL. An optional XMLTV URL accepts plain XML or gzip. Use Add direct
channel for a single HLS manifest. Previously saved manual channels stay in
the profile and can be removed by swiping left in Settings.

Open Live TV to filter by group, search channels and programs, star favorites
or play a channel. Current and next listings match tvg-id to XMLTV channel IDs.
Refresh in Settings to update the rolling 24-hour guide. Logo addresses are
parsed without automatically contacting third-party image hosts.

A channel the playlist carries more than once is one row with several sources:
one group's rows with the same tvg-id (else the same name), and rows the
playlist tags with the same `x-same-channel` value. The player lists them best
first and switches between them. On Wi-Fi it checks the others once playback is
steady and moves to a better one by itself, once. A source you pick stays. On
cellular it starts on the best listed one and checks only while the list is open.

Use authorized feeds over HTTPS. The app uses the system network policy for
playlist and guide imports and refuses HTTPS downgrades. A channel at a plain
HTTP address plays without a prompt. Certificate validation stays on.

Imports are URL-based. The app accepts UTF-8 playlists up to 16 MiB and
30,000 channels and guides up to 96 MiB expanded and 100,000 matching
programs. A failed playlist import leaves the previous list intact. If the
same guide fails to refresh, prior listings are retained with a warning.
The account holds a random reference to a protected, backup-excluded local
file. Disconnecting removes that profile's file.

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
