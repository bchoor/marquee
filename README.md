# Marquee

**The smallest full streaming app for Android TV.**

![Stream stats over Big Buck Bunny](docs/screens/stats-overlay.png)

*The stream stats panel over Big Buck Bunny, drawn from the current panel with example values (film © Blender Foundation, CC BY 3.0).*

Marquee plays what your add-ons find, on your TV, with a remote. It works with **Stremio and Nuvio add-ons and accounts**, and with your own Jellyfin or Emby library. It has its own player and its own screens, with no web page inside. It comes with no content of its own.

## Key takeaways

- **Tiny and fast.** About 4.2 MB, and 21,125 lines of app code, roughly 13 times smaller than the most similar open-source app.
- **Plays almost at once.** It starts from the front of the file instead of waiting for the end, so a slow source starts in seconds.
- **Scrub with pictures.** See where you will land before you let go, and share those pictures between TVs.
- **Sources that look after themselves.** A dead source hands over to the next, and live games quietly look for a better one.
- **Yours to shape.** Small enough to read and change, with optional plugins and an optional home server.

## How it fits together

```mermaid
flowchart LR
    subgraph accounts["Your accounts"]
        SN["Stremio / Nuvio<br/>account and add-ons"]
        TR["Trakt"]
    end
    subgraph info["Info and libraries"]
        TM["TMDB"]
        JF["Jellyfin / Emby"]
        LV["Live TV playlists<br/>and guide"]
    end
    TV(["Marquee<br/>on your TV"])
    SN -- "catalogs and sources" --> TV
    TR -- "watchlist and progress" --> TV
    TM -- "posters, cast, details" --> TV
    JF -- "your library" --> TV
    LV -- "channels" --> TV
    subgraph optional["Optional, on your home network"]
        MS["marquee-server"]
        PL["Plugins"]
        DL["Radarr, Sonarr, Sportarr,<br/>AltMount, TorBox"]
    end
    TV -. "shared pictures, settings,<br/>downloads" .-> MS
    MS -.- PL
    MS -.- DL
```

*Solid lines: what Marquee uses on its own. Dotted: the optional home server, its plugins and download tools.*

<!-- DEMO VIDEO: the short demo and the loops go here, below the intro and above "Press play". -->

## Press play. It plays.

Most players wait for a file's table of contents before they show a picture. In many video files that table sits at the very end, and a slow source can take minutes to hand it over.

Marquee does not wait. It plays from the front of the file at once and fetches the table of contents on a second, patient connection while you watch. When it arrives, it slides in quietly and nothing stops. If you skip ahead before it lands, Marquee makes its best guess and corrects itself.

- A slow source that took minutes now starts in about 3 seconds.
- Sources known to start slowly always start this way.
- Any other source can too: turn on *Early start on every source* in Settings. It is off by default, and we have not yet timed it on every kind of source.
- The next episode's sources are fetched while the current one plays.

## Find your spot in one glance

Hold left or right and a small picture shows where you will land, with the time. Let go, and playback jumps there.

- The TV makes the pictures itself while it plays, and keeps making them without slowing playback.
- Pictures from a library file come from your Jellyfin or Emby server.
- With the optional home server, every TV in the house shares them, so the second TV starts with the pictures already made.

![Holding Right on Big Buck Bunny: the preview card shows where you will land](docs/screens/scrub.gif)

*Holding Right on Big Buck Bunny from a Jellyfin library, where the pictures are ready from the first second (© Blender Foundation, CC BY 3.0).*

## Never miss the game

- **A dead source never ends your show.** The next one starts from the same spot, and the dead one is marked DOWN and sorted last for a week.
- **Live games check their own sources.** After 20 seconds of smooth playback, Marquee tests your other sources one at a time in the background. If a better one turns up, it says so on screen for 10 seconds, and you press OK to switch.
- **Sports play like channels.** Live, Upcoming and Reruns, and you can follow the games you care about. Sources are only looked up for the game you pick, rest on, or follow.
- **Live TV with your own channels.** Add M3U playlists, more than one if you like, and an XMLTV guide. Favourites and recents are kept, and shared between TVs with the home server.

## One app for the whole house

Sign in with a QR code from your phone. Everyone in the house gets their own profile, with their own add-ons, My List and watch progress. A profile can have a PIN.

- Add, rename and remove profiles from the TV.
- *Who's watching?* is the first screen on launch.
- A new TV needs only the account sign-in, and Trakt if you use it. Your Jellyfin sign-in and your home server address come along with it.

## Small enough to make your own

- **About 4.2 MB** to install.
- **21,125 lines of code** in the TV app. We counted other open-source Android TV apps the same way (code lines only, no blanks, comments or tests, December 2026). They run from 27,638 lines, for a client that talks to one server only, up to 712,873. The app most like Marquee has 284,777 lines, about 13 times more.
- The optional home server adds 8,676 lines of Go.

Small means you can read it, change it and take it your own way.

- **Add content sources with plugins.** A plugin brings its own sign-in and catalog, and shows up in Marquee as if it were any add-on. Start from the [example plugin](server/examples/plugin-example/main.go) and the [plugin guide](server/docs/plugins.md).
- **The server is plain HTTP.** Another client, or your own screens, can use the same routes the app does. They are listed in the [server README](server/README.md).
- **Not a kit yet.** The building blocks for screens exist inside the app, but they are not documented as a kit. A UI kit is planned.

## Cinema-quality picture and sound on any TV, with any soundbar

- **Picture:** video goes straight to the TV's own decoder, so 4K, HDR10 and Dolby Vision look the way they do in the TV's own apps.
- **Sound:** some TVs won't pass certain formats to a soundbar, and some soundbars can't play them. Marquee turns DTS, DTS-HD and TrueHD into Dolby Digital 5.1 live, at 640 kb/s. Dolby Digital, Dolby Digital Plus and Atmos pass straight through.

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

*A DTS 5.1 track turned into Dolby Digital 5.1 live, as the stats panel shows it. Drawn from the current panel with example values.*

## Also included

- **Browse and search:** catalogs in rows with year and IMDb rating on every poster, people search, cast pages, and sources ranked by picture and sound.
- **Your library:** play your Jellyfin or Emby server. With the home server, send a movie to Radarr or an episode to Sonarr from the title page.
- **Sports replays:** UFC and F1, streamed straight away or played from your own library.
- **Night dimmer, trailers and stream stats** in the player.

## The home server (optional)

[marquee-server](server/README.md) is a small server for your home network, in Go, as one Docker image. It keeps what your TVs share: scrub pictures, favourites, recents, settings and sources marked down. It also connects the TV to your Radarr, Sonarr and Sportarr, and hosts plugins. The app works without it.

## Install

1. Download an APK from the [latest release](https://github.com/bchoor/marquee/releases/latest). There are two: `marquee-arm32` for 32-bit ARM TVs (the common case) and `marquee-arm64` for 64-bit ARM TVs.
2. Install it on your TV.
3. Open Marquee and sign in.

New builds install over the old one. To build it yourself, run **Actions → Build → Run workflow**, or see [RELEASING.md](RELEASING.md).

## Credits and licence

Marquee began from the TV code of [dx.bi](https://github.com/notdxbi/dxbi-stremio), and the player has since been rewritten. [NOTICE.md](NOTICE.md) keeps the credit that licence asks for. Marquee is not made or endorsed by dx.bi.

Marquee, the app and the server, is under the [GNU General Public License v3.0 or later](LICENSE). [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
