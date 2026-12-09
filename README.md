# Marquee

**The smallest full streaming app for Android TV.**

![Stream stats over Big Buck Bunny](docs/screens/stats-overlay.png)

*The stream stats panel over Big Buck Bunny, drawn from the current panel with example values (film © Blender Foundation, CC BY 3.0).*

Works with **Stremio and Nuvio add-ons and accounts**, and with your own Jellyfin or Emby library.

<!-- DEMO VIDEO: the short demo and the loops go here, below the intro. -->

## Why Marquee exists

It started on one living-room TV. The add-ons were great, the apps around them were not. Some opened a web page dressed up as a TV app. Some sat on a spinner for a minute before the first frame. Some sent DTS to a soundbar that could not play it, and the room went quiet. And all of them were so big that fixing any of it meant learning a codebase the size of a small city.

So we built the app we wanted to sit down with: one that plays the moment you press play, finds its own way around a dead source, sounds right on any soundbar, and is small enough that one person can read the whole thing.

## What we believe

- **The remote is the whole interface.** Every screen is built for a D-pad, not a mouse. Nothing jumps while you move, and nothing waits on the network while you scroll.
- **Waiting is a bug.** If a picture can be on screen now, it should be.
- **Your sources are yours.** Marquee brings no content of its own. It plays what your add-ons, your library and your playlists offer, and treats them all the same.
- **Small is a feature.** Every line we do not write is a line that cannot break, and a line you do not have to read.

## Key takeaways

- **Tiny and fast.** About 4.2 MB, and 21,125 lines of app code, roughly 13 times smaller than the most similar open-source app.
- **Plays almost at once.** It starts from the front of the file instead of waiting for the end, so a slow source starts in seconds.
- **Scrub with pictures.** See where you will land before you let go, and share those pictures between TVs.
- **Sources that look after themselves.** A dead source hands over to the next, and live games quietly look for a better one.
- **Yours to shape.** Small enough to read and change, with optional plugins and an optional home server.

## What makes it different

### Press play. It plays.

Most players will not show a picture until they have read a file's table of contents, and in many files that table sits at the very end. On a slow source, that can mean minutes of spinner.

Marquee starts from the front and reads the table of contents on a second, patient connection while you are already watching. When it arrives, it slides in without a hitch. A source that used to take minutes now starts in about 3 seconds, and the next episode is lined up while this one plays.

### Find your spot in one glance

Hold left or right and a small picture shows exactly where you will land. Let go and you are there. The TV makes these pictures itself as it plays, your Jellyfin or Emby server supplies them for your own files, and with the home server every TV in the house shares them, so the second TV never starts from scratch.

![Holding Right on Big Buck Bunny: the preview card shows where you will land](docs/screens/scrub.gif)

*Holding Right on Big Buck Bunny from a Jellyfin library, with pictures ready from the first second (© Blender Foundation, CC BY 3.0).*

### Never miss the game

A source that dies mid-show is not the end of the show. The next one picks up from the same second, and the dead one is moved to the back of the line for a week.

Live games go one step further. Once a game has played smoothly for 20 seconds, Marquee quietly tries your other sources in the background. If it finds a better one, it tells you for 10 seconds, and one press of OK switches over. Sports play like channels, with Live, Upcoming and Reruns, and Live TV takes your own M3U playlists with an XMLTV guide.

### One app for the whole house

Sign in once with a QR code from your phone. Everyone gets their own profile, with their own add-ons, My List and progress, and a PIN if they want one. *Who's watching?* greets you on launch, and a new TV needs only that one sign-in to feel like home.

### Small enough to make your own

Marquee is about 4.2 MB to install and 21,125 lines of code. We counted other open-source Android TV apps the same way (code lines only, no blanks, comments or tests, December 2026): they run from 27,638 lines, for a client that talks to one server, up to 712,873. The app most like Marquee has 284,777, about 13 times more.

That size is the point. You can read it in a weekend, change what bothers you, and add sources through [plugins](server/docs/plugins.md) without touching the app at all.

## How it fits together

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

## Cinema-quality picture and sound, on any TV, with any soundbar

Video goes straight to the TV's own decoder, so 4K, HDR10 and Dolby Vision look the way they do in the TV's own apps.

Sound is where most apps give up. Some TVs will not pass certain formats to a soundbar, and some soundbars cannot play them. Marquee turns DTS, DTS-HD and TrueHD into Dolby Digital 5.1 live, at 640 kb/s, so the room never goes quiet. Dolby Digital, Dolby Digital Plus and Atmos pass straight through.

![DTS 5.1 converted live to Dolby Digital 5.1](docs/screens/sound-live.png)

*A DTS 5.1 track turned into Dolby Digital 5.1 live, as the stats panel shows it. Drawn from the current panel with example values.*

## Also included

- **Browse and search:** catalogs in rows with year and IMDb rating on every poster, people search, cast pages, and sources ranked by picture and sound.
- **Your library:** play straight from your Jellyfin or Emby server.
- **Sports replays:** UFC and F1, from your add-ons or your own library.
- **Night dimmer, trailers and stream stats** in the player.

## The home server (optional)

[marquee-server](server/README.md) is a small Go server for your home network, shipped as one Docker image. It remembers what your TVs share: scrub pictures, favourites, recents, settings and sources marked down. It is also where plugins live. The app works fine without it.

## Install

1. Download an APK from the [latest release](https://github.com/bchoor/marquee/releases/latest). There are two: `marquee-arm32` for 32-bit ARM TVs (the common case) and `marquee-arm64` for 64-bit ARM TVs.
2. Install it on your TV.
3. Open Marquee and sign in.

New builds install over the old one. To build it yourself, run **Actions → Build → Run workflow**, or see [RELEASING.md](RELEASING.md).

## Credits and licence

Marquee began from the TV code of [dx.bi](https://github.com/notdxbi/dxbi-stremio), and the player has since been rewritten. [NOTICE.md](NOTICE.md) keeps the credit that licence asks for. Marquee is not made or endorsed by dx.bi.

Marquee, the app and the server, is under the [GNU General Public License v3.0 or later](LICENSE). [NOTICE.md](NOTICE.md) says which part is which, and [REUSE.toml](REUSE.toml) lists every file.
