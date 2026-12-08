# marquee-server

The [Marquee](https://github.com/bchoor/marquee) TV app works on its own against your Stremio account. Adding marquee-server unlocks more:

- scrub pictures (BIF): a TV makes them while it plays a film and hands them in; the server keeps them and gives them to the next TV. The server makes none itself and never reads a stream
- your Emby or Jellyfin library (Plex later)
- movielib (showlib later)
- TMDB lookups, with the key held on the server

The app talks to the server directly over plain HTTP routes; it is not a Stremio add-on. marquee-server never touches swarms, feednet or indexers.

Status: `/server.json` reports a feature `true` only when this build implements it.

## Routes

| Route | Returns |
|---|---|
| `GET /healthz` | `ok`, always open |
| `GET /server.json` | capability document |
| `GET /icon.png` | the app icon, for the Unraid template (always open) |
| `GET /tmdb/3/...` | cached TMDB lookups |
| `GET /events` | server-sent events: `movielib.queue` when the download queue changes; a `: ping` comment every 25 s |
| `GET /household` / `PUT /household` | what every TV shares: `{traktClientId,traktClientSecret,mainName,profiles:[{name,avatar}],updatedAt}`; a PUT older than the held copy answers 409; a PUT with a new Trakt Client ID that Trakt refuses answers 422 (502 when Trakt can't be reached) and nothing is kept. The app calls Trakt itself; the server only keeps this copy for new TVs |
| `GET /dead-sources` / `POST /dead-sources` | sources marked DOWN on any TV: `{"marks":{key:{at,dead}}}` (`dead: false` is a clear; the newer wins; a week kept) |
| `GET /prefs?profile=` / `PUT /prefs?profile=` | favourites, recents and settings, one key per row in `<SERVER_DATA>/marquee.db` (SQLite). GET answers `{"prefs":[{profile,key,value,at}]}` for that profile plus the household (profile `""`), built as JSON by SQLite. PUT takes one key: `{key,value,at,deleted}`; profile empty is the household; a change older than the held one answers 409. Keys: `live_fav/<channel>`, `live_recent/<channel>`, `setting/<name>` |
| `GET /scrub/{fileKey}.bif?title=&durationMs=` / `.json` | the stored scrub pictures (BIF) for a file, or for another file of the same title and length (within 10 s); 404 when there are none. Nothing is ever made: `url=` and `make=` are ignored. A library file (`jf-`/`em-` key) gets the media server's own pictures |
| `PUT /scrub/{fileKey}.bif?title=&durationMs=` | a client that made the pictures itself hands the finished BIF in (at most 64 MB); a file that already has its set keeps it |
| `PUT /scrub/{fileKey}.part.bif?title=&durationMs=` | the pictures a client has made so far (a BIF with an empty entry for each spot not made yet), sent about every minute and when the film closes; never served as the full set, removed when the full set arrives |
| `GET /scrub/{fileKey}.part.bif?title=&durationMs=` | the part set of this file, or of another file of the same title and length with the most pictures; 404 when there is none or the full set is stored. Another play starts from it and makes only the missing spots |
| `DELETE /scrub/{fileKey}` | 200, does nothing; older apps send it when playback ends |
| `GET /plugins` | configured plugins and whether each is up (empty list when none) |
| `/plugins/{id}/{op}/...` | passed through to a plugin; see [docs/plugins.md](docs/plugins.md) |
| `GET /plugins/{id}/stremio/manifest.json` | the same plugin as a Stremio add-on (rows, meta, streams with DRM details) |

TMDB answers carry `X-Server-Cache` (hit, miss or stale).

What the TVs share (`/household`, `/dead-sources`) is kept in `<SERVER_DATA>` (mode 600). The household's Trakt client secret sits there like the server's other keys, so the server belongs on the home network only (or behind `SERVER_TOKEN`). It is never logged.

With `SERVER_TOKEN` set, send `Authorization: Bearer <token>` or prefix the path with `/k/<token>/`. Never expose the server to the internet.

## Environment

All optional. One `.env` file works for Docker, Compose and Unraid.

The admin page (Settings, Integrations) can set the keys and addresses too. It keeps them in `<data>/settings.json` (mode 600), they win over the environment, and saving one restarts the server in place (same process id) to apply it.

| Variable | Default | Notes |
|---|---|---|
| `SERVER_LISTEN` | `:8098` | |
| `SERVER_TOKEN` | unset | shared token; unset = open (LAN only) |
| `SERVER_DATA` | `/data` | |
| `JELLYFIN_URL`, `JELLYFIN_API_KEY`, `JELLYFIN_USER_ID` | unset | |
| `JELLYFIN_PUBLIC_URL` | = `JELLYFIN_URL` | base put in stream URLs |
| `EMBY_URL`, `EMBY_API_KEY`, `EMBY_USER_ID`, `EMBY_PUBLIC_URL` | unset | |
| `TMDB_TOKEN` | unset | read token or API key |
| `SCRUB_ENABLED` | `true` | keep and serve the scrub pictures the TVs hand in |
| `movielib_URL`, `movielib_API_KEY` | unset | downloads go through movielib; its Connect, Webhook can call `POST /movielib/webhook` so the queue updates at once |
| `sportlib_URL`, `sportlib_API_KEY` | unset | sports replay downloads go through sportlib (`/sportlib/event`, `/sportlib/releases`, `/sportlib/grab`, `/sportlib/queue`) |
| `streammount_URL`, `streammount_DOWNLOAD_KEY` | unset | sports replays stream from feednet through streammount: `GET /sportlib/streams?eventId=` lists sportlib's feednet releases as streammount play links (needs sportlib too); the key is streammount's stremio download key |
| `streammount_dlfile_HOST` | unset | host name put in place of a literal private IP in a release's dlfile link (streammount refuses IPs, accepts names); the port stays |
| `showlib_URL`, `showlib_API_KEY` | unset | TV episode downloads go through showlib (`/showlib/episode`, `/showlib/releases`, `/showlib/grab`, `/showlib/queue`) |
| `MARQUEE_PLUGINS`, `MARQUEE_PLUGIN_TOKEN` | unset | content-source plugins, each its own HTTP service: `id=url,...`; see [docs/plugins.md](docs/plugins.md) and the reference [example plugin](examples/plugin-example/main.go) |

## Run

```sh
docker run -d --name marquee-server \
  -p 8098:8098 \
  -v /path/to/appdata/marquee-server:/data \
  --env-file server.env \
  ghcr.io/bchoor/marquee-server:latest

curl http://localhost:8098/server.json
```

The container runs as uid 99, gid 100 (not root).

The image is amd64 only, built on Debian bookworm.

## Build

```sh
go build ./... && go vet ./...
docker build -t marquee-server .
```

## Licence

marquee-server is part of Marquee and is under the [GNU General Public License v3.0 or later](../LICENSE).

- Anyone may use, change and share it, including commercially.
- Anyone who distributes a changed version must offer its source under the same licence.
- Earlier versions stay available under the licence they were published with (Apache-2.0, then PolyForm Noncommercial 1.0.0).
- Third-party parts keep their own licences: see [NOTICE.md](../NOTICE.md).
