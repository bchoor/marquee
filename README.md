# Marquee

A small, fast, native video player for Android TV. It has its own TV screens and its own player, with no web page inside, and it works entirely with a remote.

- **Small:** under 4.4 MB. There is one APK per processor (32- and 64-bit ARM), and each carries only its own code.
- **Fast on modest TVs:** it is built for TVs with small processors and little free memory, like a Sony Bravia with 32-bit ARM, and it also runs on 64-bit devices such as the Fire TV Cube. Blur, animation and artwork stay on; speed comes from doing less work per frame, not from cutting the look.
- **Your sources:** sign in with a Stremio account to use its add-ons and library, connect your own Emby server, and add Trakt and TMDB for catalogs and watchlists. Marquee comes with no content of its own.

## Picture and sound

- **Video goes to the TV's own decoder.** Every format the TV's hardware can decode plays on it directly, including 4K, HDR10 and Dolby Vision, so the picture is what the TV shows from its own apps.
- **Sound is converted live when it has to be.** Some TVs won't hand certain formats to the soundbar (Sony TVs and TrueHD), and some soundbars can't play them (Bose and DTS). Marquee decodes DTS, DTS-HD and TrueHD in software with FFmpeg and re-encodes them in real time to Dolby Digital 5.1 at 640 kb/s, so every channel still reaches the soundbar. Dolby Digital, Dolby Digital Plus and Atmos in DD+ pass straight through.

![Stream stats over Big Buck Bunny](docs/screens/stats-overlay.png)

*Stream stats while playing Big Buck Bunny (© Blender Foundation, CC BY 3.0).*

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

*A DTS 5.1 track converted live to Dolby Digital 5.1 at 640 kb/s on a 32-bit Sony Bravia, using 9% of its 4 cores.*

## What it does

- **Home:** catalogs in rows, with each title's year and IMDb rating. A banner at the top shows the focused title.
- **Search:** keeps a history of recent searches. Long-press removes one, and there's a "Clear history" button.
- **Title page:** details on the left and sources on the right.
  - Sources are ranked by picture (4K > 1080p > 720p, Dolby Vision > HDR > SDR) and then by sound (Atmos > TrueHD > … > DTS last).
  - Each source card shows its resolution, picture and sound, the edition (Extended, Theatrical, Director's Cut) and the size.
  - Filters: All / 4K / 1080p picks one resolution. DV and Atmos can be switched on together, and a source must have every one that's on.
- **Trailers:** play in Marquee's own player, read with [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor). If YouTube can't be read, the trailer falls back to YouTube's embedded player.
- **Player:** built on Media3 / ExoPlayer.
  - Subtitles have a modern look: white text with a soft shadow, small and low on the screen.
  - A busy server (HTTP 429) is retried with backoff. A source that sends nothing for 90 s stops with that reason.
  - While a source starts, the loading words say what's happening and how fast the file arrives.
  - Stream stats appear in columns: video, audio and what reaches the TV, network and buffer, the display, and the TV's memory, CPU and GPU.

## Building

The app builds in GitHub Actions: **Actions → Build → Run workflow**. The signed APKs, one per processor (`marquee-arm32.apk`, `marquee-arm64.apk`), are the run's `marquee` artifact.

To build it locally you need JDK 17 or 21, the Android SDK (platform 35) and the NDK for the Dolby Digital encoder:

```bash
native/ffmpeg/build.sh      # builds libffmpegJNI.so (FFmpeg with only the DTS/TrueHD decoders and ac3 encoder) into app/src/main/jniLibs
./gradlew assembleFullRelease   # signed if keystore.properties or the DXBI_TV_KEYSTORE* variables are set
./gradlew bundlePlayRelease     # the Google Play build: no NewPipe, no movielib, no home-network defaults, TVs only
```

Release builds carry 32- and 64-bit ARM code. Releases are signed with the key Marquee has always used, so a new build installs over the copy on the TV.

### marquee-server

The optional server lives in [`server/`](server/README.md). The server workflow publishes its image, `ghcr.io/bchoor/marquee-server`. To build and run it yourself:

```bash
cd server
go vet ./... && go build ./...
docker build -t marquee-server .
docker run -d -p 8098:8098 -v /path/to/data:/data marquee-server
curl http://localhost:8098/server.json
```

Its settings are listed in [server/README.md](server/README.md).

## Credits

Only the video player is borrowed. Marquee's player (`PlayerActivity`, `PlayerControls` and the small helpers around them) started as the player in [dx.bi](https://github.com/notdxbi/dxbi-stremio) TV by notdxbi. Everything else, including the screens, source ranking, the live sound converter and the stats, is Marquee's own. Marquee is not made or endorsed by dx.bi. See [NOTICE.md](NOTICE.md).

## Licence

Marquee (the app and marquee-server in `server/`) is under the [GNU Affero General Public License v3.0 or later](LICENSE): anyone may use, change and share it, including commercially, and anyone who runs a changed version for others over a network must offer them its source. The player code that came from dx.bi stays GPL-3.0-or-later, which GPL-3.0 allows to be combined with AGPL code. Earlier versions stay available under the licence they were published with (Apache-2.0, then PolyForm Noncommercial 1.0.0). [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
