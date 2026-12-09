# Marquee

**A small, fast, native streaming app for Android-based TVs (Google TV, Android TV and Fire TV), built on Stremio and Nuvio add-ons.**

<!-- DEMO VIDEO: the short demo goes here. -->

Marquee is a foundation app. It gets the basics right (a picture the moment you press play, screens that never stutter, sound that works with your soundbar, sources that look after themselves) and stays small enough that you can shape it into your own media setup. It is not a replacement for Stremio or Nuvio. It is for people who want to customise how they watch.

## Why we built it

It started with sound. DTS doesn't play on many soundbars, and TrueHD doesn't pass through properly from apps that run on the TV itself. That is a limit of apps on Android-based TVs, not of the TV or the soundbar. Stremio couldn't work around it, and Nuvio's settings didn't go far enough.

The few apps that did handle it ran a web browser inside an Android app shell: slow, and clunky with a remote. We wanted a native app with smooth animation and a clean look.

And we wanted one we could actually change. Mature apps in this space run from 285,000 to over 700,000 lines of code. Marquee is about 21,000, and we plan to keep it that small as we optimise. The whole app is a 4.2 MB download, and much of that is libraries, such as the video player and the FFmpeg audio converter. From day one it has used protocols people already know, Stremio and Nuvio add-ons and Trakt, rather than inventing its own.

## Where it stands

| Goal | Where we are | Next |
|---|---|---|
| Small | 21,125 lines of app code, 4.2 MB to install | Modular builds: leave out what you don't need, such as Live TV or the sound converter, for an even smaller app |
| Smooth | The screen thread only draws; everything slow runs on side threads | A published memory figure |
| Fast to play | Slow on-demand sources start in about 3 seconds instead of minutes | On by default for every video |
| Sound that works | DTS, DTS-HD and TrueHD converted live to Dolby Digital 5.1 | More TVs and soundbars tested |
| Live that holds up | Background source checks and a cushion that adapts to spiky streams | More devices and networks tested |

We think these are in a good place. What we lack is data: we have tested on a Sony Bravia and a Fire TV Cube only. If you run Marquee on something else, please [tell us how it goes](https://github.com/bchoor/marquee/issues). We are also working on a Play Store release, so anyone who doesn't want to touch a thing can install it and go.

## What makes it different

### 1. Small, native and smooth

Marquee is written in Kotlin for the TV, not wrapped around a web page. It is small to download, small to read and light to run. One rule shapes every screen: the thread that draws the screen only draws. Fetching, parsing and anything slow happen on side threads, so moving the remote never stutters. A build check fails any change that breaks this.

![Holding the D-pad down and across the Movies rows: posters and the header keep up](docs/screens/home-scroll.gif)

*Moving fast across the Movies rows with the remote, on the Android TV emulator.*

### 2. Press play. It plays.

Many video files keep their index, the map of where each second lives, at the very end. A typical player fetches that map before it shows anything, and on a slow source that can take minutes.

Marquee plays from the front straight away. A second, low-priority request waits for the index in the background, and when it lands, Marquee slips it into the player without a pause. A source that used to take minutes now shows a picture in about 3 seconds.

![A typical player waits for the end index; Marquee plays from the front and slips the index in later](docs/screens/fast-start.gif)

*How it works. Times are illustrative: the slow read is drawn at about 90 seconds, within the 1 to 3 minutes seen on cold sources.*

### 3. Scrub pictures for any video

Hold left or right and a small picture shows exactly where you will land. Most apps only have these pictures for a library that made them ahead of time. Marquee makes them itself, for any on-demand video from any source, in the background while you watch and without slowing playback. Within minutes the whole video is covered: a sitcom episode quickly, a four-hour event takes longer.

With the optional home server the pictures are stored and shared, so every TV in the house has them next time. Files from your Jellyfin or Emby library use the library's own pictures from the first second.

![Holding Right on Big Buck Bunny: the preview card shows where you will land](docs/screens/scrub.gif)

*Holding Right on Big Buck Bunny from a Jellyfin library (© Blender Foundation, CC BY 3.0).*

*Clip to come: a video from an add-on, pictures filling in as it plays.*

### 4. Sound that works with your soundbar

Marquee checks what your TV and soundbar can take. When they can't take DTS, DTS-HD or TrueHD, it converts the track live to Dolby Digital 5.1 at 640 kb/s, so the room never goes quiet. Dolby Digital, Dolby Digital Plus and Atmos pass straight through. Video goes to the TV's own decoder, so 4K, HDR10 and Dolby Vision look the way they do in the TV's own apps.

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

*A DTS 5.1 track turned into Dolby Digital 5.1 live, as the stats panel shows it. Drawn from the current panel with example values; a real capture is to come.*

### 5. Find the title, then the right source

Search titles, people and cast, with similar titles on every page and a page for every cast member. Once you pick a title, the source list is yours to narrow: tap a filter chip, and only the matching sources stay. It is an expert's view today, and the ranking of sources keeps getting better.

![Ticking 4K, then Dolby Vision, then HDR: the source list narrows as each chip is ticked](docs/screens/source-filter.gif)

*Narrowing the sources with filter chips. The sources here are the debug build's samples.*

![From a title page to Amanda Seyfried's page, then across her films](docs/screens/cast-page.gif)

*From a title to a cast member's page, then across their films.*

### 6. Live sport that finds a better source

During a live game, Marquee quietly tests your other sources one at a time. If one is better, it tells you for 10 seconds, and one press of OK switches over. When a stream is spiky but still delivering, Marquee keeps a bigger cushion behind live after a stall and drifts back as the line settles. It can't fix a broken stream, but it will work with an uneven one. And if a source dies, the next one picks up at the same second.

*Clip to come: "Better source found" and the switch.*

### 7. Live TV in the same app

We wanted one app for everything, live TV included. Add any M3U or M3U8 playlist with an XMLTV guide. Public playlists can bring in free channels from services like Samsung TV Plus, Pluto TV and Plex; which ones you use is up to you. Only M3U playlists are supported at this time.

![The channel list over a playing channel, then switching to another channel](docs/screens/live-tv.gif)

*A public M3U playlist ([iptv-org](https://github.com/iptv-org/iptv), US channels): the channel list, then a switch. Guide clip to come.*

## Built to be yours

- **Open protocols.** Stremio and Nuvio add-ons work everywhere in the app, and Trakt is built in. Want JustWatch or something else? Use an add-on, or add a direct integration.
- **Point your coding agent at it.** The code is small enough for you, or your favourite coding agent, to follow. Ask for the change you want.
- **An optional sidecar server.** [marquee-server](server/README.md) is a small Go service for your home network. It shares scrub pictures and settings between TVs, talks to tools like Radarr, and can host WebAssembly plugins for things that can't run as an add-on. These are proofs of concept, not a formal interface yet.

```mermaid
flowchart TB
    subgraph bring["What you bring"]
        direction LR
        A["Stremio / Nuvio<br/>account and add-ons"]
        L["Jellyfin / Emby<br/>library"]
        P["Live TV<br/>playlists"]
    end
    TV(["Marquee on your TV"])
    subgraph info["Looked up for you"]
        direction LR
        T["TMDB<br/>posters and details"]
        K["Trakt<br/>watchlist and progress"]
    end
    subgraph home["Optional, on your home network"]
        direction LR
        S["marquee-server<br/>shared pictures and settings"]
        G["Plugins<br/>extra sources and tools"]
    end
    bring --> TV
    info --> TV
    TV -.-> S
    S -.-> G
```

*Solid arrows: what Marquee needs on its own. Dotted: the optional home server and its plugins.*

## Also included

Profiles for everyone in the house with QR sign-in from your phone, My List and watch progress per profile, trailers, a night dimmer and a stream stats panel.

## What's inside

| Part | What it is |
|---|---|
| `app/` | The TV app, in Kotlin: screens, player, sources, settings |
| `native/ffmpeg/` | A custom FFmpeg build with only what the sound converter needs: the DTS and TrueHD decoders and the Dolby Digital encoder |
| `server/` | The optional home server, in Go |
| `tools/` | Scripts for building, releasing and checking screens on the emulator |

The app leans on a few well-known libraries rather than writing its own: Media3 (ExoPlayer) to play video, OkHttp for the network, Coil for pictures, ZXing for sign-in QR codes, and Kotlin coroutines for the side threads. Every library and its licence is listed in [NOTICE.md](NOTICE.md).

Today these all ship in one app. We see room to split parts into modules, so you can build only what you use: leave out Live TV or the sound converter, and your app gets even smaller.

## Install

1. Download an APK from the [latest release](https://github.com/bchoor/marquee/releases/latest). There are two: `marquee-arm32` for 32-bit ARM TVs (the common case) and `marquee-arm64` for 64-bit ARM TVs.
2. Install it on your TV.
3. Open Marquee and sign in.

New builds install over the old one. To build it yourself, run **Actions → Build → Run workflow**, or see [RELEASING.md](RELEASING.md).

## Licence

Marquee, the app and the server, is under the [GNU General Public License v3.0 or later](LICENSE). [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
