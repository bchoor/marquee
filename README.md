# Marquee

**Marquee TV: a small, fast, native app for Android TV, Google TV and Fire OS that plays your Stremio and Nuvio add-ons. DTS and TrueHD are converted live to Dolby Digital 5.1, so sound works on any soundbar, and preview thumbnails work on any video.**

New here? [Install on Fire Stick and Google TV](https://marquee.icaruslab.dev/firestick) · [DTS with no sound on a soundbar](https://marquee.icaruslab.dev/dts-soundbar) · [Marquee, Stremio and Nuvio](https://marquee.icaruslab.dev/compare)

<p align="center">
  <a href="https://github.com/bchoor/marquee/releases/latest"><b>⬇️ Download Marquee for your TV</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/bchoor/marquee/issues"><b>💬 Report a bug or ask</b></a>
  &nbsp;·&nbsp;
  <a href="https://buymeacoffee.com/bchoor"><b>☕ Support Marquee</b></a>
</p>

<p align="center">
  <a href="https://github.com/bchoor/marquee/releases/latest"><img alt="release" src="https://img.shields.io/github/v/release/bchoor/marquee?label=release&color=d9381e"></a>
  <img alt="Android TV · Google TV · Fire OS" src="https://img.shields.io/badge/Android%20TV%20%C2%B7%20Google%20TV%20%C2%B7%20Fire%20TV-222">
  <a href="LICENSE"><img alt="license GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-222"></a>
  <a href="https://buymeacoffee.com/bchoor"><img alt="Buy Me a Coffee" src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-support-ffdd00?logo=buymeacoffee&logoColor=white"></a>
</p>

> [!NOTE]
> Marquee is a personal project, shared in case it is useful to others. It is built with the help of AI coding agents. It is not affiliated with or endorsed by Stremio or Nuvio, and it hosts no content. Marquee uses Trakt but is not endorsed or certified by Trakt.

<!-- DEMO VIDEO: the short demo goes here. -->

Marquee is a foundation app. It gets the basics right (a picture the moment you press play, screens that never stutter, sound that works with your soundbar, sources that look after themselves) and stays small enough that you can shape it into your own media setup. It is not a replacement for Stremio or Nuvio. It is for people who want to customise how they watch.

## Why it exists

It started with sound. DTS doesn't play on many soundbars, and TrueHD doesn't pass through properly from apps that run on the TV itself. That is a limit of apps on Android-based TVs, not of the TV or the soundbar. Stremio couldn't work around it, and Nuvio's settings didn't go far enough.

The few apps that did handle it ran a web browser inside an Android app shell: slow, and clunky with a remote. Marquee is a native app instead, with smooth animation and a clean look.

It is also meant to be easy to change. Mature apps in this space run from 285,000 to over 700,000 lines of code. Marquee is about 21,000, and the plan is to keep it that small while optimising. The whole app is a 4.2 MB download, and much of that is libraries, such as the video player and the FFmpeg audio converter. From day one it has used protocols people already know, Stremio and Nuvio add-ons and Trakt, rather than inventing its own.

## Where it stands

| Goal | Where it stands | Next |
|---|---|---|
| Small | 21,125 lines of app code, 4.2 MB to install | Modular builds: leave out what you don't need, such as Live TV or the sound converter, for an even smaller app |
| Smooth | The screen thread only draws; everything slow runs on side threads | A published memory figure |
| Fast to play | Slow on-demand sources usually start in under 10 seconds instead of minutes; a cold file can take longer | On by default for every video |
| Sound that works | DTS, DTS-HD and TrueHD converted live to Dolby Digital 5.1 | More TVs and soundbars tested |
| Live that holds up | Background source checks and a cushion that adapts to spiky streams | More devices and networks tested |

These are in a good place. What is missing is data: Marquee has been tested on only a handful of devices, on Android TV and Fire OS. If you run it on another device, please [report how it goes](https://github.com/bchoor/marquee/issues). A Play Store release is also in progress, so anyone who doesn't want to touch a thing can install it and go.

## What makes it different

### 1. Small, native and smooth

Marquee is written in Kotlin for the TV, not wrapped around a web page. It is small to download, small to read and light to run. One rule shapes every screen: the thread that draws the screen only draws. Fetching, parsing and anything slow happen on side threads, so moving the remote never stutters. A build check fails any change that breaks this.

![Moving across the rows of a catalog](docs/screens/home-rows.gif)

*Demo add-on serving Blender open movies (CC BY), recorded on the emulator.*

### 2. Press play. It plays.

Some sources are slow to start, because the file has to be fetched from a cold store first. Many video files keep their index, the map of where each second lives, at the very end, and a typical player waits for it before it shows anything.

Fast start plays from the front straight away, much like live TV. Meanwhile a separate background task loads the end index lazily, in parallel. As soon as it arrives, the full experience (seeking and scrub pictures) switches on, and nothing playing is interrupted. You start watching at once instead of waiting for the whole file.

Fast start suits some sources and not others, so it is a setting for each add-on (Settings > Add-ons), off until you turn it on.

![Side by side on the same slow file: with Fast start off the player waits for the index; with Marquee's fast start it plays at once and the index arrives later](docs/screens/fast-start.gif)

*The same film (Sintel, © Blender Foundation, CC BY 3.0) from a stand-in source with a slow index, recorded on the emulator. Left, Fast start off: the picture waits for the index. Right, Fast start on: the picture starts at once and the index slips in while the film plays.*

### 3. Preview thumbnails for any video

Hold left or right and a small picture shows exactly where you will land. Most apps only have these pictures for a library that made them ahead of time. Marquee makes them itself, for any on-demand video from any source, in the background while you watch and without slowing playback. Within minutes the whole video is covered: a sitcom episode quickly, a four-hour event takes longer.

With the optional sidecar the pictures are stored and shared, so every TV in the house has them next time. Files from your Jellyfin library use the library's own pictures from the first second.

![Scrub pictures in three chapters: holding Right, a film from an add-on, and how the pictures are made](docs/screens/scrub.gif)

*Three chapters, named in the tabs above the video. 1: holding Right on a library film. 2: the same from an add-on, with pictures Marquee made itself. 3: a first play of Sintel, with the stats panel's Thumbnail Scrubbing rows outlined: the index read, one picture a minute, then every 10 seconds. Blender open movies (CC BY 3.0); sped up in places.*

### 4. Sound that works with your soundbar

Marquee checks what your TV and soundbar can take. When they can't take DTS, DTS-HD or TrueHD, it converts the track live to Dolby Digital 5.1 at 640 kb/s, so the room never goes quiet. Dolby Digital, Dolby Digital Plus and Atmos pass straight through. Video goes to the TV's own decoder, so 4K, HDR10 and Dolby Vision look the way they do in the TV's own apps.

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

*A DTS 5.1 track turned into Dolby Digital 5.1 live, as the stats panel shows it. Drawn from the current panel with example values; a real capture is to come.*

### 5. Find the title, then the right source

Search titles, people and cast, with similar titles on every page and a page for every cast member. Once you pick a title, the source list is yours to narrow: tap a filter chip, and only the matching sources stay. It is an expert's view today, and the ranking of sources keeps getting better.

![Find a title in six chapters: narrowing the sources, search, a title page, a cast member's page, Discover, then Like these](docs/screens/find.gif)

*Six chapters, named in the tabs above the video; the ticks on the bar mark each one. Open films come from the demo add-on (Blender Foundation, CC BY). Search's people, the cast page, Discover and Like these run on TMDB, so those chapters show real posters and photos from TMDB.*

### 6. Live sport that finds a better source

During a live game, Marquee quietly tests your other sources one at a time. If one is better, it tells you for 10 seconds, and one press of OK switches over. When a stream is spiky but still delivering, Marquee keeps a bigger cushion behind live after a stall and drifts back as the line settles. It can't fix a broken stream, but it will work with an uneven one. And if a source dies, the next one picks up at the same second.

![Live TV: sources checked in the background, the stats panel, then Better source found](docs/screens/live-sources.gif)

*Five chapters, named in the tabs above the video; the dimmed screen points at what to watch: the sources being checked, the stats panel's cushion and gaps while source 1 struggles, the stall, the better-source prompt and the switch. A real live women's volleyball match with two sources; parts sped up 1.5×.*

### 7. Live TV in the same app

One app for everything, live TV included. Add M3U playlists with an XMLTV guide, browse channels by group, star favorites, jump back through recents, and pick between a channel's sources. Public playlists can bring in free channels from services like Samsung TV Plus, Pluto TV and Plex; which ones you use is up to you. Only M3U playlists are supported at this time.

![Live TV in six chapters: groups, the guide with what's on now and next, playlists, favorites, recents, then picking a channel's source](docs/screens/live-tv.gif)

*Six chapters, named in the tabs above the video; the dimmed screen points at what to watch. A demo playlist and guide of open films (Blender Foundation, CC BY 3.0), recorded on the emulator.*

## Built to be yours

- **Open protocols.** Stremio and Nuvio add-ons work everywhere in the app, and Trakt is built in. Want JustWatch or something else? Use an add-on, or add a direct integration.
- **Point your coding agent at it.** The code is small enough for you, or your favourite coding agent, to follow. Ask for the change you want.
- **An optional sidecar.** [marquee-server](server/README.md) is a small Go service that runs as one Docker container next to the setup you may already have. The app on its own only plays; the sidecar does the jobs a TV app can't do well by itself:
  - **Downloads.** Press Download on a title and the sidecar hands it to your library manager, which sends it to your download client, and when the file lands in your library it shows up in Marquee as the Top pick for that title.
  - **Shared scrub pictures and settings**, so every TV in the house has them.
  - **Extensions**, including WebAssembly ones, for things that can't run as an add-on. These are proofs of concept, not a formal interface yet.

![Download on Tears of Steel: the sidecar finds releases through your library manager, which hands one to the download client, and the finished file becomes the top source, from your own library](docs/screens/download.gif)

*The download flow on the emulator, with stand-ins for the library manager, the download client and Jellyfin, and the open film Tears of Steel (© Blender Foundation, CC BY 3.0). The download is shortened and sped up; Marquee itself finds the finished file in the library, ranks it first and plays it.*

![How Marquee fits together: content sources and info feed the app on your TV; the optional sidecar hosts extensions](docs/screens/how-it-fits.svg)

*Solid arrows work on their own. Dotted links appear only when the optional sidecar is set up.*

## Also included

Profiles for everyone in the house with QR sign-in from your phone, My List and watch progress per profile, trailers, a night dimmer and a stream stats panel.

## What's inside

| Part | What it is |
|---|---|
| `app/` | The TV app, in Kotlin: screens, player, sources, settings |
| `native/ffmpeg/` | A custom FFmpeg build with only what Marquee needs: the DTS and TrueHD decoders and the Dolby Digital encoder for sound, and H.264 and HEVC decoders for scrub pictures on TVs that cannot make them themselves |
| `server/` | The optional sidecar (marquee-server), in Go, shipped as a Docker container |
| `tools/` | Scripts for building, releasing and checking screens on the emulator |

The app leans on a few well-known libraries rather than writing its own: Media3 (ExoPlayer) to play video, OkHttp for the network, Coil for pictures, ZXing for sign-in QR codes, and Kotlin coroutines for the side threads. Every library and its licence is listed in [NOTICE.md](NOTICE.md).

Today these all ship in one app. There is room to split parts into modules, so you can build only what you use: leave out Live TV or the sound converter, and your app gets even smaller.

## Install

1. Download an APK from the [latest release](https://github.com/bchoor/marquee/releases/latest). There are two: `marquee-arm32` for 32-bit ARM TVs (the common case) and `marquee-arm64` for 64-bit ARM TVs.
2. Install it on your TV.
3. Open Marquee and sign in.

New builds install over the old one. To build it yourself, run **Actions → Build → Run workflow**, or see [RELEASING.md](RELEASING.md).

## What Marquee is not

Marquee hosts no content and ships with no add-ons. What you watch comes from the add-ons, libraries and playlists you choose to add. No analytics or ads, and nothing is sent to the developer unless you choose to send diagnostics (see the [privacy page](site/privacy.html)).

## Feedback and contributing

Bug reports and ideas are welcome in [Issues](https://github.com/bchoor/marquee/issues), and pull requests too. Small, focused changes are easiest to review. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Credits

The clips in this README use open films from the Blender Foundation (Big Buck Bunny, Sintel, Tears of Steel, Elephants Dream), under Creative Commons Attribution. Posters and photos in the search, cast, Discover and Like these chapters come from TMDB.

Built with [Claude Code](https://claude.com/claude-code).

## Support

Marquee is free. If it's useful to you, you can [buy the developer a coffee](https://buymeacoffee.com/bchoor).

## Licence

Marquee, the app and the server, is under the [GNU General Public License v3.0 or later](LICENSE). [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
