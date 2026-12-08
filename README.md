# Marquee

A small, fast, native video app for Android TV. It has its own TV screens and its own player, with no web page inside, and it works entirely with a remote.

- **Small:** under 4.4 MB. One APK per processor (32- and 64-bit ARM), each carrying only its own code.
- **Fast on modest TVs:** built for small processors and little free memory, like a Sony Bravia with 32-bit ARM. It also runs on 64-bit devices such as the Fire TV Cube. Blur, animation and artwork stay on; speed comes from doing less work per frame, and the main thread only draws.
- **Your sources:** sign in with a Nuvio account (its profiles and add-ons) or a Stremio account, connect your own Jellyfin or Emby server, and add Trakt and TMDB for catalogs and watchlists. Marquee comes with no content of its own.

![Stream stats over Big Buck Bunny](docs/screens/stats-overlay.png)

*Stream stats while playing Big Buck Bunny (© Blender Foundation, CC BY 3.0).*

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

*A DTS 5.1 track converted live to Dolby Digital 5.1 at 640 kb/s on a 32-bit Sony Bravia, using 9% of its 4 cores.*

## What matters most

1. **Small and fast.** Under 4.4 MB, built for a 32-bit Sony Bravia, and the main thread only draws.
2. **Playback that starts almost at once.** Video goes straight to the TV's own decoder, and the file's index no longer holds up the first picture. See [Near-instant start](#near-instant-start).
3. **Scrubbing with pictures.** Hold left or right and the timeline shows the frame you would land on. See [Scrubbing](#scrubbing).
4. **Sources that are found and checked for you.** Marquee finds new sources and checks them in the background, most of all for live sports: a dead one is skipped, a better one is offered, and a failing game switches over by itself. See [Live TV](#live-tv) and [Sports](#sports).
5. **Modular on purpose.** Content sources are plugins, the TV talks to marquee-server over plain HTTP, and anyone can build their own screens on top. See [Build on it](#build-on-it).

## Profiles and Nuvio

Nuvio is how Marquee handles more than one person in the house. One Nuvio account carries every profile, and each TV that signs in gets the same ones.

- **Sign in:** a TV code (a QR code and a short code to approve on nuvio.tv from your phone) or email and password. A Stremio account works too, and sits beside a Nuvio account as one extra profile named Stremio.
- **Who's watching?** The first screen on launch. Profiles come in the account's order with their names and pictures, and a profile with a PIN asks for it. With nobody signed in, Marquee goes straight to Nuvio's sign-in.
- **Per profile:** its own add-ons, library (watchlist) and watch progress, kept on the Nuvio account. The account's first profile is the main one. Add, rename and remove profiles from the TV.
- **Carried to every TV:** a profile's Jellyfin sign-in, and the marquee-server address, so a new TV needs nothing typed beyond the Nuvio sign-in.
- **No key built in:** Nuvio's backend is found at run time, and the sign-in stays on the TV.

## Near-instant start

A Matroska film keeps its index (the *Cues*) at the end of the file, and an MP4 keeps its `moov` there when it isn't laid out for streaming. A player that waits for that index has to read the far end of the file before it shows anything. On a cold searchsrc file, a read that far takes 1 to 3 minutes, while the first bytes come back fast.

Marquee starts from the front instead:

1. **Start index first.** The picture plays from the front of the file at once, with no index. A seek before the index arrives lands by byte position (a guess from the file's length and duration) and reads on to the next cluster.
2. **End index on the side.** A second, patient connection of its own, with no read timeout, asks for the index while you watch. When it lands, it swaps in quietly: later seeks use it, and nothing playing is touched.
3. **Resume still lands right.** A resume plays from the front first, then jumps once the first picture is up.

What this removes is the wait on the far read, so time to first picture is set by how fast the first bytes arrive. The stream stats show `End index: Waiting / Ready / None in file`.

- **searchsrc and streammount:** always on. streammount's MKV can name its Cues only through a second SeekHead, which Marquee follows.
- **cachesvc and every other source:** *Early start on every source* in Settings, off by default. Live TV and swarms are unchanged.
- **Limits:** an MP4 with its index at the end can't show a picture without it, so it can't be helped this way.

Not measured: this README has no before and after time to first picture. Each play logs one line with the host and the milliseconds to the first picture, so the numbers can be read from the log.

## Scrubbing

- **While you hold a direction:** the timeline shows a small picture of where you would land, with the time, and playback jumps once you let go.
- **Where the pictures come from:**
  - The TV makes them from the file while it plays, for MKV, MP4 and .ts, and hands them to marquee-server about every minute, so a film closed halfway keeps its pictures.
  - A library file (Jellyfin or Emby) uses the media server's own pictures.
  - A second TV, or the same TV next time, starts from what is stored and makes only the missing spots. Another file of the same title and length (within 10 s) reuses them too.
- **Without marquee-server,** the TV still makes pictures for the film it is playing.

![Scrubbing at 1:06: the preview card shows the frame near 1:00](docs/screens/scrub-1.png)

![Scrubbing at 1:28: the card shows the frame near 1:20](docs/screens/scrub-2.png)

![Scrubbing at 1:36: the card shows the frame near 1:30](docs/screens/scrub-3.png)

*Holding Right on a 3 minute test film. The card shows the frame from the nearest 10 s step, a few seconds behind the head.*

## Browse

- **Home:** catalogs in rows. Every poster shows its year and IMDb rating, then your thumb if you set one. The banner shows the focused title, who stars in it and who directed it.
- **Genre chips:** up to three, softly coloured by kind, on the banner, title pages and the player's Info panel.
- **Search:** the TV's own keyboard, a history of recent searches (long-press removes one), and people as well as titles.
- **Title pages:**
  - Movie: the full story, tagline, director and writer, and a row of cast faces. OK on a face opens that person's page with their titles.
  - Show and episode: full story, starring, guest stars, directors and writers.
  - Sources sit on the right, ranked by picture (4K > 1080p > 720p, Dolby Vision > HDR > SDR), then by sound (Atmos > TrueHD > … > DTS last).
  - Each source card shows resolution, picture, sound, edition (Extended, Theatrical, Director's Cut) and size. Filters: All / 4K / 1080p, plus DV and Atmos, which can be combined.
  - Downloads show up as sources once they finish.
- **Night dimmer:** a switch and a strength setting that dim the whole app and the player.
- **Trailers:** play in Marquee's own player, read with [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor). If YouTube can't be read, the trailer falls back to YouTube's embedded player.

## Live TV

- Channels in two panels: a section and a group on the left, channels on the right. Favourites and recents are kept, and shared between your TVs when marquee-server is connected.
- **Smooth by design:**
  - A cushion that grows after a stall and drifts back when the stream is steady.
  - Connection stats read by delivery and gaps, not buffer size, with a bar chart of the last 30 seconds against what the stream needs.
  - Sources are checked in the background. When a better one exists, Marquee offers it, and the offer takes the remote.
  - A source marked down on one TV is skipped on the others.

## Sports

- **Live, Upcoming and Reruns** in the same two-panel layout as Live TV. Games play like Live TV channels: sources are checked lazily and fail over by themselves, with English first.
- **Following:** long OK on a game follows it. Followed games sit at the top, live ones first.
- **Replays:** UFC by year and F1 by season, on their own page. Replays can stream from feednet through streammount, or be downloaded through sportlib and played from your library.
- Which leagues exist is decided at the source. Marquee shows what the source serves.

## Downloads

With marquee-server connected, a title page can send a movie to movielib or a TV episode to showlib. Progress shows in Sources, and a finished download plays from your Jellyfin or Emby library.

## Picture and sound

- **Video goes to the TV's own decoder.** Everything the hardware can decode plays directly, including 4K, HDR10 and Dolby Vision, so the picture matches the TV's own apps.
- **Sound is converted live when it has to be.** Some TVs won't pass certain formats to the soundbar (Sony TVs and TrueHD), and some soundbars can't play them (Bose and DTS). Marquee decodes DTS, DTS-HD and TrueHD in software with FFmpeg and re-encodes them in real time to Dolby Digital 5.1 at 640 kb/s. Dolby Digital, Dolby Digital Plus and Atmos in DD+ pass straight through.
- **Player:** built on Media3 / ExoPlayer.
  - Subtitles: white text with a soft shadow, small and low on the screen.
  - Scrub pictures on the timeline, shared through marquee-server so the next TV gets them without making its own.
  - A busy server (HTTP 429) is retried with backoff. A source that sends nothing for 90 s stops with that reason.
  - While a source starts, the loading words say what's happening and how fast the file arrives. A jump that is still loading shows on the timeline.
  - Stream stats in columns: video, audio and what reaches the TV, network and buffer, the display, and the TV's memory, CPU and GPU.

## Build on it

Marquee is meant to be taken apart and added to.

- **Plugins add content sources.** A plugin is a WebAssembly module marquee-server runs, or any HTTP service in any language. It brings its own sign-in, catalog and stream and licence URLs, and the TV's own Widevine does the decrypting. Start from the [reference plugin](server/examples/plugin-example/main.go) and the contract in [server/docs/plugins.md](server/docs/plugins.md). Every plugin is also served as a Stremio add-on.
- **The server is plain HTTP.** Scrub pictures, household state, library, downloads and TMDB are ordinary routes, listed in [server/README.md](server/README.md). Another client, such as your own TV screens or a phone, can use the same ones the app does.
- **A plugin's rows use the app's own screens.** Turn a plugin on in Settings and its catalog rows, title pages and sources appear on Marquee's own screens, with a page of its own in the side menu. No UI code is needed.
- **Building new screens in the app means writing Kotlin, with shared pieces.** Every screen extends `PageActivity` (`Frame.kt`), which brings the side menu, the sheet, Back and the remote's *zones* (`Zone`: what each key does at an edge). Parts to compose: `Hero`, `Tabs`, `PillRow`, `Flow`, `Sheet`, `MetaLine`, and in `Ui.kt` the labels, badges, scrollers, `PaneList` and `swapIn` for lists that redraw only what changed. Sports, collections and title pages are built from these.
- **What is missing:** these pieces are internal, not a documented kit. Screens like Home (`HomeActivity.kt`) and the title page (`TitleActivity.kt`, about 3,000 lines) are large Activities, not layouts you declare, and there is no plugin API for custom screens, only for content. A list on a new screen is code, not configuration.
- **Stremio add-ons work as they are.** Sign in with a Stremio account and its add-ons and library appear.

## marquee-server

An optional home server in [`server/`](server/README.md) (Go, standard library, one Docker image: `ghcr.io/bchoor/marquee-server`). It keeps what the TVs share and talks to your media stack:

- scrub pictures, favourites, recents and settings, and sources marked down
- your Jellyfin or Emby library
- movielib, showlib and sportlib downloads, and streammount sports streams
- TMDB lookups, with the key held on the server

It belongs on your home network only. Settings and routes are in [server/README.md](server/README.md).

## Building

The app builds in GitHub Actions: **Actions → Build → Run workflow**. The signed APKs, one per processor (`marquee-arm32.apk`, `marquee-arm64.apk`), are the run's `marquee` artifact. Releases are cut as described in [RELEASING.md](RELEASING.md).

To build locally you need JDK 17 or 21, the Android SDK (platform 35) and the NDK for the Dolby Digital encoder:

```bash
native/ffmpeg/build.sh          # builds libffmpegJNI.so (FFmpeg with only the DTS/TrueHD decoders and ac3 encoder) into app/src/main/jniLibs
./gradlew assembleFullRelease   # signed if keystore.properties or the DXBI_TV_KEYSTORE* variables are set
./gradlew bundlePlayRelease     # the Google Play build: no NewPipe, no movielib, no home-network defaults, TVs only
```

Releases are signed with the key Marquee has always used, so a new build installs over the copy on the TV.

## Credits

Marquee's player started from [dx.bi](https://github.com/notdxbi/dxbi-stremio) TV by notdxbi, and a few of its files still derive from it. [NOTICE.md](NOTICE.md) lists them. Marquee is not made or endorsed by dx.bi.

## Licence

Marquee (the app and marquee-server in `server/`) is under the [GNU General Public License v3.0 or later](LICENSE): anyone may use, change and share it, including commercially, and anyone who distributes a changed version must offer its source under the same licence. Earlier versions stay available under the licence they were published with (Apache-2.0, then PolyForm Noncommercial 1.0.0). [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
