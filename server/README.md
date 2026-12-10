# marquee-server

**An optional home server that makes every TV in the house feel like one.**

[Marquee](../README.md) works on its own. Add this server on your home network and your TVs stop keeping things to themselves.

## What it adds

- **Scrub pictures, made once.** A TV makes the pictures while it plays and hands them in. The next TV, or the next play, starts with them ready. A film closed halfway keeps what was made, and another copy of the same film reuses them. The server stores and serves the pictures; it never makes them and never reads a stream.
- **Settings that follow you.** Favourites, recents, settings, profiles, your Trakt app keys, and sources any TV found dead, shared by every TV.
- **Downloads from the title page.** Any installed download extension takes a movie, an episode or a game, and the TV shows its progress with a cancel button.
- **Your Jellyfin or Emby library,** and movie and people lookups, with the key kept on the server.
- **Extensions.** Add your own content sources, each with its own sign-in and catalog. They show up on the TV like any add-on. See the [extension guide](docs/extensions.md).
- **An admin page** in your browser, for settings, extensions, TVs and scrub pictures.

The server knows no download service by name. Each one is an extension, and the server only passes calls through.

## Small

8,676 lines of Go: the standard library, plus SQLite for settings and a WebAssembly runtime for extensions. A small admin page. One Docker image.

## Install

1. Run the image on a machine on your home network:

```sh
docker run -d --name marquee-server \
  -p 8098:8098 \
  -v /path/to/appdata/marquee-server:/data \
  --env-file server.env \
  ghcr.io/bchoor/marquee-server:latest
```

2. Check it answers: `curl http://localhost:8098/server.json`
3. Open `http://<server>:8098/` in a browser to fill in your keys, or put them in `server.env` (every setting is listed below).
4. On the TV, give Marquee the server's address.

- The image is amd64 only, on Debian bookworm, and runs as uid 99, gid 100 (not root).
- One `.env` file works for Docker, Compose and Unraid.
- Keep it on your home network. Never expose it to the internet.

# Reference

`/server.json` reports a feature `true` only when this build implements it, so an older server and a newer app agree on what works. The app talks to the server over plain HTTP routes.

## Settings

Everything is optional. The admin page (Settings, Integrations) can set the keys and addresses too. It keeps them in `<data>/settings.json` (mode 600), they win over the environment, and saving one restarts the server in place (same process id) to apply it.

| Variable | Default | Notes |
|---|---|---|
| `SERVER_LISTEN` | `:8098` | |
| `SERVER_TOKEN` | unset | shared token; unset = the server makes one on first start and keeps it in `<SERVER_DATA>/server-token` (mode 600). The API is never open. |
| `SERVER_DATA` | `/data` | |
| `JELLYFIN_URL`, `JELLYFIN_API_KEY`, `JELLYFIN_USER_ID` | unset | |
| `JELLYFIN_PUBLIC_URL` | = `JELLYFIN_URL` | base put in stream URLs |
| `EMBY_URL`, `EMBY_API_KEY`, `EMBY_USER_ID`, `EMBY_PUBLIC_URL` | unset | same, for Emby |
| `TMDB_TOKEN` | unset | read token or API key |
| `SCRUB_ENABLED` | `true` | keep and serve the scrub pictures the TVs hand in |
| `MARQUEE_EXTENSIONS`, `MARQUEE_EXTENSION_TOKEN` | unset | extensions as `id=url,...` (more can be browsed and added on the admin page); see [docs/extensions.md](docs/extensions.md) and the [example extension](examples/extension-example/main.go) |

## Routes

Open routes: `GET /healthz`, `GET /icon.png` and the admin page's files. Everything else needs the token. Only the Stremio add-on routes (`/extensions/{id}/stremio/...`) answer other web sites (CORS); calls from a sandboxed page (`Origin: null`) reach only `/extensions/...`.

| Route | Returns |
|---|---|
| `GET /server.json` | capability document |
| `GET /tmdb/3/...` | cached TMDB lookups. The answer carries `X-Server-Cache` (hit, miss or stale) |
| `GET /search/people` | people search |
| `GET /events` | server-sent events: `download` when an extension download changes state, and a `: ping` comment every 25 s |
| `GET` / `PUT /household` | what every TV shares: `{traktClientId,traktClientSecret,mainName,profiles:[{name,avatar}],updatedAt}`. A PUT older than the held copy answers 409. A PUT with a Trakt Client ID that Trakt refuses answers 422 (502 when Trakt can't be reached) and nothing is kept. The app calls Trakt itself |
| `GET` / `POST /dead-sources` | sources marked DOWN on any TV: `{"marks":{key:{at,dead}}}`. `dead: false` is a clear, the newer mark wins, a week is kept |
| `GET` / `PUT /prefs?profile=` | favourites, recents and settings, one key per row in `<SERVER_DATA>/marquee.db` (SQLite). GET answers `{"prefs":[{profile,key,value,at}]}` for that profile plus the household (profile `""`). PUT takes one key `{key,value,at,deleted}`; a change older than the held one answers 409. Keys: `live_fav/<channel>`, `live_recent/<channel>`, `setting/<name>` |
| `GET /scrub/{fileKey}.bif?title=&durationMs=` (or `.json`) | the stored scrub pictures for a file, or for another file of the same title and length (within 10 s). 404 when there are none. Nothing is ever made here. A library file (`jf-` or `em-` key) gets the media server's own pictures |
| `PUT /scrub/{fileKey}.bif?...` | a client hands in the finished BIF (at most 64 MB). A file that already has its set keeps it |
| `PUT` / `GET /scrub/{fileKey}.part.bif?...` | the pictures made so far (an empty entry for each spot not made yet), sent about every minute and when the film closes. Never served as the full set, and removed when the full set arrives. Another play starts from the best part set and makes only the missing spots |
| `DELETE /scrub/{fileKey}` | 200, does nothing; older apps send it when playback ends |
| `GET /downloads`, `GET /downloads/extensions` | the merged queue of every download extension, and the download extensions |
| `GET /extensions`, `/extensions/{id}/{op}/...` | configured extensions and whether each is up, and calls passed through to an extension |
| `GET /extensions/{id}/stremio/manifest.json` | the same extension as a Stremio add-on (rows, meta, streams with DRM details) |
| `/admin/...`, `GET /usage` | what the admin page uses |

## Keeping it safe

- Keep it on the home network. Never expose it to the internet.
- Send the token as `Authorization: Bearer <token>`, or prefix the path with `/k/<token>/` where a header can't be sent. The admin page asks for it once and keeps it in that browser.
- What the TVs share (`/household`, `/dead-sources`) lives in `<SERVER_DATA>` (mode 600), and the household's Trakt client secret sits there like the server's other keys. It is never logged.
- Stream URLs are never logged, only their host.

## Build

```sh
go build ./... && go vet ./...
docker build -t marquee-server .
```

The admin page is a small TypeScript app in `ui/`, built into the image.

## Licence

marquee-server is part of Marquee and is under the [GNU General Public License v3.0 or later](../LICENSE).

- Anyone may use, change and share it, including commercially.
- Anyone who distributes a changed version must offer its source under the same licence.
- Earlier versions stay available under the licence they were published with (Apache-2.0, then PolyForm Noncommercial 1.0.0).
- Third-party parts keep their own licences: see [NOTICE.md](../NOTICE.md).
