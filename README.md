# Marquee

A native Android TV app for watching what your [Stremio](https://www.stremio.com) add-ons find. It has its own TV screens and its own player, and no web page. It is made for a Sony Bravia (32-bit ARM) and also runs on 64-bit ARM devices such as the Fire TV Cube. It works with a remote.

You sign in with your Stremio account, and Marquee uses that account's add-ons (for example Torrentio with Real-Debrid, or AIOStreams) and your library.

## What it does

- **Home:** your add-ons' catalogs in rows, with each title's year and IMDb rating. A banner at the top shows the focused title.
- **Search:** keeps a history of recent searches. Long-press removes one, and there's a "Clear history" button.
- **Title page:** details on the left and sources on the right.
  - Sources are ranked by picture (4K > 1080p > 720p, Dolby Vision > HDR > SDR) and then by sound (Atmos > TrueHD > … > DTS last).
  - Each source card shows its resolution, picture and sound. It also shows flags such as Instant, the edition (Extended, Theatrical, Director's Cut) and the size.
  - Filters: All / 4K / 1080p picks one resolution. DV, Atmos and Instant can be switched on together, and a source must have every one that's on.
- **Trailers:** play in Marquee's own player, read with [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor). If YouTube can't be read, the trailer falls back to YouTube's embedded player.
- **Player:** built on Media3 / ExoPlayer.
  - DTS and TrueHD are decoded in software with FFmpeg, then sent to the TV as Dolby Digital 5.1 at 640 kbps, encoded live. This keeps all the channels on soundbars that can't take DTS.
  - Subtitles have a modern look: white text with a soft shadow, small and low on the screen.
  - A busy source (HTTP 429) is retried with backoff. A source that sends nothing for 90 s stops with that reason.
  - While a source starts, the loading words say what's happening. For example, "Easynews is preparing the file…", then how fast it arrives.
  - Stream stats appear in columns: video, audio and what reaches the TV, network and buffer, the display, and the TV's memory, CPU and GPU.

## Building

The app builds in GitHub Actions: **Actions → Build → Run workflow**. The signed APK is the run's `marquee` artifact.

To build it locally you need JDK 17 or 21, the Android SDK (platform 35) and the NDK for the Dolby Digital encoder:

```bash
native/ac3enc/build.sh      # builds libac3enc.so (FFmpeg's ac3 encoder) into app/src/main/jniLibs
./gradlew assembleRelease   # signed if keystore.properties or the DXBI_TV_KEYSTORE* variables are set
```

Release builds carry 32- and 64-bit ARM code. Releases are signed with the key Marquee has always used, so a new build installs over the copy on the TV.

## Credits

Marquee is built on [dx.bi](https://github.com/notdxbi/dxbi-stremio) by notdxbi. Its player (`PlayerActivity`, `PlayerControls`, `TvAudioSink` and the code around them) started as dx.bi TV's player. Marquee is not made or endorsed by dx.bi. See [NOTICE.md](NOTICE.md).

## Licence

Marquee's own code is Apache-2.0. The player code that came from dx.bi stays GPL-3.0-or-later, so the app as a whole is distributed under GPL-3.0-or-later. [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
