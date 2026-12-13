# Marquee: a native Android TV app for Stremio and Nuvio add-ons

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
> Marquee is beta software. Expect bugs and changes. It hosts no content, ships with no add-ons, and is not affiliated with Stremio, Nuvio or Trakt.

Marquee plays your Stremio and Nuvio add-ons on Google TV, Android TV and Fire OS. It is written from scratch in Kotlin for the remote and small enough to customize yourself.

![Highlights: scrub pictures, search, episodes, Discover and sports](docs/screens/highlights.gif)

## Features

<table>
<tr>
<td width="50%" valign="top">
<h3>🔎 Browse and find</h3>
<ul>
<li>Stremio and Nuvio add-ons</li>
<li>Search by title, person or cast</li>
<li>Similar titles and a page for every cast member</li>
<li>Profiles with QR sign-in, Trakt and Jellyfin</li>
<li>My List and watch progress per profile</li>
</ul>
</td>
<td width="50%" valign="top">
<h3>▶️ Playback</h3>
<ul>
<li>Scrub pictures for any video, from any source</li>
<li>Jellyfin files use the library's own scrub pictures</li>
<li>4K, HDR10 and Dolby Vision on the TV's own decoder</li>
<li>DTS and TrueHD converted live for soundbars</li>
<li>Stats panel, trailers and a night dimmer</li>
</ul>
</td>
</tr>
<tr>
<td width="50%" valign="top">
<h3>📡 Live</h3>
<ul>
<li>Live TV from M3U playlists with a guide</li>
<li>Favorites, recents and groups</li>
<li>Better-source switching during live sport</li>
<li>The next source picks up if one drops</li>
</ul>
</td>
<td width="50%" valign="top">
<h3>⚙️ Under the hood</h3>
<ul>
<li>Native Kotlin, about a 4 MB download</li>
<li>FFmpeg trimmed to the three codecs it needs</li>
<li>Scrub pictures from keyframes, playback first</li>
<li>The screen thread only draws, checked on every build</li>
</ul>
</td>
</tr>
</table>

## Roadmap

| ✅ Shipped | 🛠️ Next |
|---|---|
| Stremio and Nuvio add-ons | Google Play release (in testing) |
| Scrub pictures for any video | Modular builds: leave out what you don't use |
| Live TV with a guide | More watch-history services besides Trakt |
| Better-source switching for live sport | More TVs and soundbars tested |
| Profiles, Trakt and Jellyfin | |
| Optional server: downloads, shared scrub pictures, extensions | |

## Installation

1. Download an APK from the [latest release](https://github.com/bchoor/marquee/releases/latest): `marquee-arm32` for most TVs, `marquee-arm64` for 64-bit ARM TVs.
2. Install it on your TV.
3. Open Marquee and sign in with your Stremio account.

New builds install over the old one. To build it yourself, see [RELEASING.md](RELEASING.md).

## Compatibility

Runs on Android TV, Google TV and Fire OS. Tested on a handful of TVs and streaming boxes so far. [Tell us](https://github.com/bchoor/marquee/issues) how it runs on yours.

## Optional server

[marquee-server](server/README.md) is a small Go service in one Docker container. It adds downloads to your media library, shares scrub pictures and settings across every TV in the house, and hosts extensions.

## Contributing

Bugs and ideas go in [Issues](https://github.com/bchoor/marquee/issues). Pull requests are welcome; small, focused changes are easiest to review. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Privacy

No analytics, no ads, no crash reporting. See the [privacy page](site/privacy.html).

## Support

Marquee is free. If you like it, you can [buy the developer a coffee](https://buymeacoffee.com/bchoor).

## License

GPL-3.0-or-later. See [LICENSE](LICENSE), [NOTICE.md](NOTICE.md) and [REUSE.toml](REUSE.toml).

## Gallery

### Search
Search movies, shows, people and collections, with suggestions as you type. Rest on a poster to see the full story.

![Search for Foundation: suggestions, then shows, films, people and collections](docs/screens/tour-search.gif)

### Discover
Browse by genre, industry, years and rating, or start from a title you like and get more like it.

![Discover: rows of popular and top-rated titles with filters](docs/screens/tour-discover.gif)

### A TV show
Every show gets one clean page. Seasons and episodes are one press down, then similar titles and the cast.

![A show page: episodes by season, similar titles, then cast](docs/screens/tour-show.gif)

### Collections
Collections keep whole film series together. Open one and the next film you haven't watched is up first.

![A film collection with its films in order](docs/screens/tour-collections.gif)

### Sports
Live games, what's coming up and replays, grouped by sport. Pick a league, then a game.

![Sports: live, upcoming and previously aired games by sport](docs/screens/tour-sports.gif)

### Scrub pictures
Hold left or right and a picture shows where you will land. Marquee makes these on the TV for any video, while you watch. Jellyfin files use the library's own pictures.

![Scrub pictures: holding Right, a film from an add-on, and how the pictures are made](docs/screens/scrub.gif)

### Find a title
Search by title, person or cast. Each title shows similar titles, each cast member has a page, and filter chips narrow the sources.

![Narrowing the sources, search, a title page, a cast member's page, Discover, then Like these](docs/screens/find.gif)

### Live sport source switch
During a live game, Marquee checks your other sources in the background. When one is better, it offers it, and one press of OK switches.

![Sources checked in the background, the stats panel, then Better source found](docs/screens/live-sources.gif)

### Live TV
Add an M3U playlist with an XMLTV guide. Browse by group, star favorites, jump back through recents, and pick a channel's source.

![Groups, the guide, playlists, favorites, recents, then picking a channel's source](docs/screens/live-tv.gif)

### Download with the optional server
Press Download on a title. The server hands it to your library manager, and when the file lands it becomes the top source.

![The server finds a release through your library manager, and the finished file becomes the top source](docs/screens/download.gif)

### Sound conversion
When your soundbar can't play DTS or TrueHD, Marquee converts it live to Dolby Digital 5.1. The stats panel shows it happening.

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

Clips use open films from the Blender Foundation (CC BY), recorded on the emulator. Posters and photos come from TMDB; sports listings come from the user's add-ons. Built with [Claude Code](https://claude.com/claude-code).
