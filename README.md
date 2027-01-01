# Marquee

**Marquee TV: a small, fast, native app for Android TV, Google TV and Fire OS that plays your Stremio and Nuvio add-ons. It converts DTS and TrueHD surround live to Dolby Digital 5.1 for soundbars that need it, and shows preview thumbnails as you scrub through video files.**

New here? [Install on Fire Stick and Google TV](https://marquee.icaruslab.dev/firestick) · [DTS with no sound on a soundbar](https://marquee.icaruslab.dev/dts-soundbar) · [Marquee, Stremio and Nuvio](https://marquee.icaruslab.dev/compare)

<p align="center">
  <a href="https://github.com/bchoor/marquee/releases/latest"><b>⬇️ Download Marquee for your TV</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/bchoor/marquee/issues"><b>💬 Report a bug or ask</b></a>
  &nbsp;·&nbsp;
  <a href="https://buymeacoffee.com/bchoor"><b>☕ Support Marquee</b></a>
</p>

<p align="center">
  <a href="https://github.com/bchoor/marquee/releases/latest"><img alt="release" src="https://img.shields.io/github/v/release/bchoor/marquee?label=release&color=f5b544"></a>
  <img alt="Android TV · Google TV · Fire OS" src="https://img.shields.io/badge/Android%20TV%20%C2%B7%20Google%20TV%20%C2%B7%20Fire%20OS-222">
  <a href="LICENSE"><img alt="license GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-222"></a>
  <a href="https://buymeacoffee.com/bchoor"><img alt="Buy Me a Coffee" src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-support-ffdd00?logo=buymeacoffee&logoColor=white"></a>
</p>

> [!NOTE]
> Marquee is beta software. Expect bugs and changes. It hosts no content, ships with no add-ons, and is not affiliated with Stremio, Nuvio or Trakt.

Marquee is written from scratch in Kotlin for the remote and is small enough to customize yourself.

![Highlights: scrub pictures, search, episodes, Discover and sports](docs/screens/highlights.gif)

## Features

### Browse and find

🧩&nbsp; Stremio and Nuvio add-ons  
🔎&nbsp; Search titles, people and collections  
🎭&nbsp; Similar titles and pages for cast members  
👤&nbsp; Profiles with QR sign-in, Trakt and Jellyfin  
📌&nbsp; My List and watch progress per profile

### Playback

🖼️&nbsp; Scrub pictures for video files (not HLS or DASH yet)  
📚&nbsp; Jellyfin files use the library's scrub pictures, when it has them  
🌈&nbsp; 4K, HDR10 and Dolby Vision, where your TV supports them  
🔊&nbsp; DTS and TrueHD converted live for soundbars  
📊&nbsp; Stats panel, trailers and a night dimmer

### Live

📺&nbsp; Live TV from M3U playlists with a guide  
⭐&nbsp; Favorites, recents and groups  
🏆&nbsp; Offers a better source during a live stream  
🔁&nbsp; Moves to the next source if a live one fails

### Under the hood

⚡&nbsp; Native Kotlin, a download under 5 MB  
✂️&nbsp; FFmpeg trimmed to the few codecs it needs  
🎞️&nbsp; Scrub pictures from keyframes, playback first  
🧵&nbsp; Network and parsing stay off the screen thread

## Roadmap

| Area | Status | Today | Next |
|---|---|---|---|
| 🧩 Add-ons | ✅ Shipped | Stremio and Nuvio add-ons work | Test across a wider set of add-ons |
| 🎨 Skins | ✅ Shipped | Classic and Modern | Make new skins easy to build |
| 🖼️ Scrub pictures | ✅ Shipped | Video files | HLS and DASH streams |
| 📺 Live TV and sport | ✅ Shipped | M3U playlists, guide, better-source switching | |
| 👤 Profiles and sync | ✅ Shipped | QR sign-in, Trakt, Jellyfin | More watch-history services |
| 🗄️ Optional server | ✅ Shipped | Extensions (downloads and more), shared scrub pictures and settings | |
| 🛒 Google Play | 🧪 In testing | Not public yet | Public release |
| 📦 Modular builds | 🛠️ Planned | One app with everything | Leave out what you don't use |
| 📱 Device coverage | 🛠️ Ongoing | A handful of TVs and boxes | More TVs and soundbars |

## Installation

1. Download an APK from the [latest release](https://github.com/bchoor/marquee/releases/latest): `marquee-arm32` for most TVs, `marquee-arm64` for 64-bit ARM TVs.
2. Install it on your TV.
3. Open Marquee and sign in with your Stremio or Nuvio account.

New builds install over the old one. To build it yourself, see [RELEASING.md](RELEASING.md).

## iPhone and iPad

There is also a native app for iOS 26 and iPadOS 26, in [ios/](ios/). No ready-made app is provided, so you build it from source and install it yourself.

It signs in with your Stremio or Nuvio account, picks sources that suit the device, downloads titles to watch offline within a storage limit, and plays Live TV from M3U playlists.

![Marquee on iPhone: Home, a film, a show and Discover](docs/screens/ios-iphone.png)

![Marquee on iPad: a film with its sources beside it](docs/screens/ios-ipad.png)

Taken on the iPhone and iPad simulators, on a sample account with Blender's open movies (art © Blender Foundation, CC BY 4.0, cropped, with titles added). The sources are demo data.

1. On a Mac with Xcode 26 or later, add your Apple Account in Xcode's settings.
2. Open `ios/Marquee.xcodeproj`, pick your team under Signing & Capabilities, and change the bundle identifier if Xcode asks.
3. Connect your iPhone or iPad, turn on Developer Mode if asked, and press Run.

With a free Apple Account the app stops opening after 7 days, until you run it from Xcode again. A paid developer account lasts about a year. Trakt needs the client ID of your own Trakt app.

## Compatibility

Runs on Android TV, Google TV and Fire OS. Tested on a handful of TVs and streaming boxes so far. [Tell us](https://github.com/bchoor/marquee/issues) how it runs on yours.

## Optional server

[marquee-server](server/README.md) is a small Go service in one Docker container. It shares scrub pictures and settings across the TVs in your house and hosts extensions, such as ones that add downloads to your media library.

## Contributing

Bugs and ideas go in [Issues](https://github.com/bchoor/marquee/issues). Pull requests are welcome; small, focused changes are easiest to review. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Privacy

No analytics or ads. Nothing is sent to the developer unless you choose to send diagnostics. See the [privacy page](site/privacy.html).

## Support

Marquee is free. If you like it, you can [buy the developer a coffee](https://buymeacoffee.com/bchoor).

## License

GPL-3.0-or-later. See [LICENSE](LICENSE), [NOTICE.md](NOTICE.md) and [REUSE.toml](REUSE.toml).

## Gallery

### Search
Search movies, shows, people and collections, with suggestions as you type. Rest on a poster to see the full story.

![Typing in Search, then resting on a result to see its story](docs/screens/tour-search.gif)

### Discover
Browse by industry, genre, studio, years and rating, or start from a title you like and get more like it.

![Discover: adding a genre filter](docs/screens/tour-discover.gif)

### A TV show
Every show gets one clean page. Seasons and episodes are one press down, then similar titles and the cast.

![A show page: play, then seasons and episodes](docs/screens/tour-show.gif)

### Collections
Collections keep whole film series together. Open one and the next film you haven't watched is up first.

![A search for a film series, then its films in order](docs/screens/tour-collections.gif)

### Sports
Live games, what's coming up and replays, grouped by sport. Pick a sport, then a game. Listings come from your sports add-ons.

![Sports: live, upcoming and previously aired games by sport](docs/screens/tour-sports.gif)

### Scrub pictures
Press left or right and a picture shows where you will land. Press OK to jump there. Marquee makes these on the TV while you watch a video file. Jellyfin files use the library's pictures, when it has them.

![Scrub pictures over Sintel: moving along the timeline](docs/screens/scrub.gif)

Recorded on an Android TV emulator with a development build made after version 0.3.56, which already has the gold look, pointed at a stand-in catalog of Blender's open movies. The playback clip is Sintel, © Blender Foundation, CC BY 3.0. Film art comes from [Blender Studio](https://studio.blender.org/films/), © Blender Foundation, CC BY 4.0, cropped, with titles added. The sources and sports listings are demo data. Built with [Claude Code](https://claude.com/claude-code).
