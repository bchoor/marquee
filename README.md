# Marquee

**A fast, native Android TV app for Stremio and Nuvio add-ons.**

<p align="center">
  <a href="https://github.com/bchoor/marquee/releases/latest"><b>⬇️ Download Marquee for your TV</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/bchoor/marquee/issues"><b>💬 Report a bug or ask</b></a>
  &nbsp;·&nbsp;
  <a href="https://buymeacoffee.com/bchoor"><b>☕ Support Marquee</b></a>
</p>

<p align="center">
  <a href="https://github.com/bchoor/marquee/releases/latest"><img alt="release" src="https://img.shields.io/github/v/release/bchoor/marquee?label=release&color=d9381e"></a>
  <img alt="Android TV · Google TV · Fire OS" src="https://img.shields.io/badge/Android%20TV%20%C2%B7%20Google%20TV%20%C2%B7%20Fire%20OS-222">
  <a href="LICENSE"><img alt="license GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-222"></a>
  <a href="https://buymeacoffee.com/bchoor"><img alt="Buy Me a Coffee" src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-support-ffdd00?logo=buymeacoffee&logoColor=white"></a>
</p>

> [!NOTE]
> Marquee hosts no content and ships with no add-ons. It is not affiliated with Stremio, Nuvio or Trakt.

Marquee plays your Stremio and Nuvio add-ons on Google TV, Android TV and Fire OS. It is native Kotlin, about a 4 MB download, and built to be changed.

## Why Marquee

- **Fast.** Native Kotlin, not a web page in a wrapper. Made for the remote.
- **Small.** A tiny download, built to run light on TV hardware.
- **Easy to customize.** The code is small and plain. Change it yourself, or point a coding agent at it.
- **Built on Stremio add-ons.** No new protocol. The add-ons you use today work as they are.

## How it's built

- **A trimmed FFmpeg.** The audio converter is an FFmpeg build with everything turned off except the three codecs it needs: two decoders and one encoder. No formats, filters, network or programs.
- **Scrub pictures from keyframes.** Marquee reads the file's index, then one keyframe per picture, and lets the TV's hardware decoder draw each one. Playback always comes first: a picture read stops the moment the player needs the connection.
- **Start from the front.** For Matroska files, Marquee follows the file's own index pointers to the few pieces it needs, then starts playing. It never reads the whole file to find them.
- **The screen thread only draws.** Fetching and parsing run in the background, and a build check blocks any change that breaks this rule.

## What it does

### Smooth on the remote

Rows move as fast as you press. Nothing slow runs on the screen thread.

![Moving across the rows of a catalog](docs/screens/home-rows.gif)

*Demo add-on serving Blender open movies (CC BY), recorded on the emulator.*

### Press play. It plays.

Many video files keep their index at the end, and most players wait for it. Marquee starts from the front and loads the index in the background. You choose which add-ons use this in Settings > Player.

### Scrub pictures for any video

Hold left or right and a picture shows where you will land. Marquee makes these itself, for any video from any source, while you watch. Jellyfin files use the library's own pictures from the first second. With the optional server, every TV in the house shares them.

![Scrub pictures in three chapters: holding Right, a film from an add-on, and how the pictures are made](docs/screens/scrub.gif)

*Blender open movies (CC BY 3.0); sped up in places.*

### Sound that works with your soundbar

When your TV or soundbar can't take DTS, DTS-HD or TrueHD, Marquee converts the track live to Dolby Digital 5.1. Dolby Digital Plus and Atmos pass straight through. Video goes to the TV's own decoder, so 4K, HDR10 and Dolby Vision look as they should.

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

*The stats panel during a live DTS to Dolby Digital conversion.*

### Find the title, then the source

Search titles, people and cast. Every title has similar titles, and every cast member has a page. Filter chips narrow the source list to what you want.

![Find a title: narrowing the sources, search, a title page, a cast member's page, Discover, then Like these](docs/screens/find.gif)

*Open films from the demo add-on (Blender Foundation, CC BY). Posters and photos from TMDB.*

### Live sport that switches to a better source

During a live game, Marquee checks your other sources in the background. When one is better, it offers it, and one press of OK switches. If a source dies, the next one picks up at the same second.

![Live TV: sources checked in the background, the stats panel, then Better source found](docs/screens/live-sources.gif)

*A live volleyball match with two sources; parts sped up.*

### Live TV in the same app

Add M3U playlists with an XMLTV guide. Browse channels by group, star favorites, jump back through recents, and pick between a channel's sources.

![Live TV: groups, the guide, playlists, favorites, recents, then picking a channel's source](docs/screens/live-tv.gif)

*A demo playlist and guide of open films (Blender Foundation, CC BY 3.0), recorded on the emulator.*

### Also included

Profiles with QR sign-in from your phone, My List and watch progress per profile, Trakt, Jellyfin, trailers, a night dimmer and a stream stats panel.

## Make it yours

- **Add-ons first.** Anything a Stremio or Nuvio add-on can do, Marquee can use.
- **Change the code.** The codebase is small and easy to follow. Ask your coding agent for the change you want.
- **Optional server.** [marquee-server](server/README.md) is a small Go service in one Docker container. It adds downloads to your library, shared scrub pictures and settings across TVs, and extensions.

![Download on Tears of Steel: the server finds releases through your library manager, and the finished file becomes the top source](docs/screens/download.gif)

*Stand-in services and the open film Tears of Steel (© Blender Foundation, CC BY 3.0); shortened and sped up.*

![How Marquee fits together: content sources and info feed the app on your TV; the optional server hosts extensions](docs/screens/how-it-fits.svg)

## What's inside

| Part | What it is |
|---|---|
| `app/` | The TV app, in Kotlin: screens, player, sources, settings |
| `native/ffmpeg/` | A minimal FFmpeg build for the audio converter: DTS and TrueHD decoders, Dolby Digital encoder |
| `server/` | The optional server (marquee-server), in Go, shipped as a Docker container |
| `tools/` | Build, release and emulator check scripts |

Libraries: Media3 (ExoPlayer), OkHttp, Coil, ZXing and Kotlin coroutines. Each one and its license is in [NOTICE.md](NOTICE.md).

## Install

1. Download an APK from the [latest release](https://github.com/bchoor/marquee/releases/latest): `marquee-arm32` for most TVs, `marquee-arm64` for 64-bit ARM TVs.
2. Install it on your TV.
3. Open Marquee and sign in.

New builds install over the old one. To build it yourself, run **Actions → Build → Run workflow**, or see [RELEASING.md](RELEASING.md).

## Privacy

No analytics, no ads, no crash reporting. See the [privacy page](site/privacy.html).

## Feedback and contributing

Bugs and ideas go in [Issues](https://github.com/bchoor/marquee/issues). Pull requests are welcome; small, focused changes are easiest to review. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Credits

Demo clips use open films from the Blender Foundation (Big Buck Bunny, Sintel, Tears of Steel, Elephants Dream) under Creative Commons Attribution. Posters and photos in search, cast, Discover and Like these come from TMDB.

Built with [Claude Code](https://claude.com/claude-code).

## Support

Marquee is free. If you like it, you can [buy the developer a coffee](https://buymeacoffee.com/bchoor).

## License

The app and the server are under the [GNU General Public License v3.0 or later](LICENSE). [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
