# Extensions

An extension adds a content source to Marquee: its sign-in, its catalog, and where
the player gets each stream and licence. marquee-server is the **host**. A
extension is either a **WebAssembly module** the host runs in its own process
(Go or Rust, sandboxed, installed from the admin page), or its **own HTTP
service**, in any language. Both answer the same contract, and the host passes
the app's calls through to them.

- **Not in the host.** No provider code is built into marquee-server; an extension is
  installed by URL, upload or file path. Private extensions stay private.
- **No DRM handling.** An extension hands the player a manifest URL and a licence
  URL. The TV's own Widevine decrypts. Extensions never extract or hold content keys.
- **Off by default.** With `MARQUEE_EXTENSIONS` unset and nothing installed or
  added on the admin page, every extension route answers 404 (`/extensions` answers an
  empty list) and nothing else changes.

A working reference extension with no account behind it lives in
[`examples/extension-example`](../examples/extension-example/main.go). Start there.

## Wiring

| Variable | Meaning |
|---|---|
| `MARQUEE_EXTENSIONS` | `id=url,id=url`. `id` is lower-case letters, digits and dashes, and must equal the extension's manifest `id`. A `file:///….wasm` path or an `https://….wasm` URL installs a WebAssembly extension (a file is installed again when it changes; a URL once, then updated from the admin page). Any other `http(s)` URL is an HTTP extension's base URL. |
| `MARQUEE_EXTENSION_TOKEN` | Optional shared secret. The host sends it on every call to an HTTP extension as `X-Marquee-Extension-Token`; an extension should refuse calls without it. |
| `MARQUEE_EXTENSION_TOKEN_<ID>` | That extension's own secret, sent in place of the shared one (id upper-cased, `-` as `_`). Give every extension its own, so one extension never holds what unlocks another. |
| `MARQUEE_EXTENSION_FETCH_TOKEN` | Optional bearer token for downloading `.wasm` files from GitHub (private release assets). Sent to GitHub hosts only. |
| `EXTENSION_CATALOGS`, `EXTENSION_HTTP` | Kept in `<data>/settings.json` (mode 600) by the admin page's Browse tab: the catalog list (tokens included) and the HTTP extensions added by address. Not meant to be set by hand. |
| `MARQUEE_EXTENSION_<ID>__<SECRET>` | A WebAssembly extension's secret (see below): id and secret upper-cased, `-` as `_`, joined by a **double** underscore, e.g. `MARQUEE_EXTENSION_EXAMPLE__API_KEY`. Wins over a value typed on the admin page. |

The host reads each manifest at start and every 5 minutes, and once more before
refusing a call to an extension it thinks is down.

## Host routes (what the app calls)

| Route | Does |
|---|---|
| `GET /extensions` | `{"api":1,"extensions":[{"id","up","error","manifest","checked"}]}` |
| `ANY /extensions/{id}/{op}/{rest...}` | Passed to the extension as `{op}/{rest...}` with the same method, query and body. `op` is one of `manifest`, `signin`, `catalog`, `stream`, `license`, `settings`, `download`; anything else is 404 at the host. |
| `GET /downloads` | The queue of every extension that is up and lists `download`, merged: `{"queue":[Entry + "extension"],"errors":{"<id>":"why"}}`. `?keys=a,b` goes to each extension as is. An extension that errors is skipped and named in `errors` (omitted when empty). |
| `GET /downloads/extensions` | `[{"id","name","kinds","send"}]` for extensions that are up and list `download`. |
| `GET /extensions/{id}/stremio/manifest.json` (and `catalog/`, `meta/`, `stream/`) | The extension as a Stremio add-on, built by the host from the contract below, so the app reuses its rows, title page and sources. Ids are `{id}:{item}`; an episode is `{id}:{series}:{season}:{episode}`. The stream carries `manifestType` and a `drm` object (`type`, `licenseUrl`, `licenseHeaders`) the player hands to its DRM session. An episode card in a row (Up next) stands for its series, with the episode's picture and `S{n} E{n}` name, `posterShape` `landscape` and the episode in `behaviorHints.defaultVideoId`. |

The host sends the extension `X-Marquee-Client` (the TV's name) and
`X-Marquee-Profile` (the app profile, when the app sends one). It never forwards
the server token. It logs extension id, operation, host and status only: extension
paths and queries can carry tokens and stream URLs, so they are never logged.
Errors from the host are JSON `{"error": "..."}`: 404 for an unknown extension or
operation, 502 when the extension is down or unreachable.

## Extension contract (what an extension answers)

All bodies are JSON unless noted. `api` is 1.

### `GET /manifest`

```json
{"id":"example","name":"Example","version":"1.0.0","api":1,
 "capabilities":["signin","catalog","stream","license","settings"],
 "signin":["device_code","password"],
 "live":false,
 "settings_page":true}
```

`capabilities` lists the operations the extension answers. `signin` lists the
methods it supports. `live` is true when it has live channels.

### Sign-in: `signin`

| Call | Answer |
|---|---|
| `GET /signin` | `{"signed_in":true,"account":"name shown to the user"}` |
| `POST /signin/start` | Device code: `{"method":"device_code","code":"ABC123","url":"https://provider/activate","interval_s":5,"expires_s":600}` |
| `POST /signin/poll` | `{"state":"pending"}`, `"done"` or `"expired"`. The app polls every `interval_s`. |
| `POST /signin/password` | Body `{"username","password"}`, answer as `GET /signin`. Only when the manifest lists `password`. |
| `DELETE /signin` | Signs out. |

The extension stores its own tokens and refreshes them. The host and the app never
see provider tokens.

### Catalog: `catalog`

Every list is paged with `offset` and `limit` and answers `total` when known.

| Call | Answer |
|---|---|
| `GET /catalog/rows` | `{"rows":[{"id","title","display","items":[Item]}]}`: the extension's home rows, which may differ per `X-Marquee-Profile`. `display` is optional: `ranked` (numbered, in the order given) or `tiles` (name tiles); anything else is ignored. |
| `GET /catalog/rows/{row}` | `{"items":[Item],"total","offset"}`: one row, paged. |
| `GET /catalog/series/{id}` | `{"series":Item,"seasons":[{"number","title","episodes"}]}` |
| `GET /catalog/series/{id}/season/{n}` | `{"items":[Item],"total","offset"}`: episodes in order. |
| `GET /catalog/item/{id}` | `Item` |
| `GET /catalog/search?q=` | `{"items":[Item]}` |
| `GET /catalog/live` | `{"items":[Item]}` with `type` `live`, when `live` is true. |

`Item`:

```json
{"id":"provider id","type":"movie|series|episode|live","title":"...","description":"...",
 "year":2024,"poster":"2:3 URL","backdrop":"16:9 URL","still":"episode 16:9 URL",
 "series_id":"...","season":1,"episode":3,"duration_s":1409,"air_date":"2026-12-01",
 "ids":{"tmdb":97257,"imdb":"tt..."},"progress":36}
```

`progress` is optional: how far the profile got (0-100), when the source knows it.

Image URLs must load without a token, because the TV fetches them directly.
`ids` lets the app merge a title with what it already knows.

### Stream: `stream`

`GET /stream/{id}`:

```json
{"manifest_url":"https://...mpd","manifest_type":"dash|hls",
 "headers":{"User-Agent":"..."},
 "drm":{"type":"widevine","license_url":"https://...","license_headers":{}},
 "subtitles":[{"url":"https://...vtt","lang":"en","label":"English"}],
 "scrub":{"kind":"images","url":"https://.../thumb?s={s}","every":10},
 "resume_s":0,"live":false}
```

`drm` is null for clear streams. `headers` are sent with every manifest and
segment request. `subtitles` is optional: side-loaded WebVTT files for a
stream whose manifest carries no text tracks. The host passes them on as the
Stremio stream's `subtitles`, and never logs their URLs.

`scrub` is optional: how the app makes scrub-bar pictures when it cannot read
the stream itself (an encrypted one, for example). With none, the app reads the
stream's keyframes. `kind` names the way; `images` means `url` gives one JPEG
for the second put in place of `{s}`, a new picture every `every` seconds, with
no token. The host passes it on as the Stremio stream's `scrub` and never logs
the link. The app skips a `kind` it does not know and makes no pictures.

Optional, `POST /stream/progress` with
`{"series","season","episode","ms","duration_ms"}`: the app reports where an
episode of the extension was left when the player closes, and `ms` equal to
`duration_ms` when it finished. An extension that keeps its own Up next uses it;
one that doesn't answers 404, which the app ignores.

### Licence: `license`

`license_url` may point at the provider directly, or back through the host at
`/extensions/{id}/license/{item}` when the provider needs the challenge wrapped or
signed. Either way the player POSTs the raw Widevine challenge and expects the
raw licence back. `POST /license/{id}`: body is the challenge bytes, answer is
the licence bytes. An extension that always uses the provider's URL may answer 501.

### Settings: `settings`

| Call | Answer |
|---|---|
| `GET /settings` | `{"fields":[{"id","label","type":"text|secret|bool|list","value"}]}`, simple fields the admin page draws. |
| `PUT /settings` | Body `{"<id>": value}`. Answer `{"saved":true}`. |
| `GET /settings/page` | Optional HTML page of the extension's own (`settings_page: true`), for richer settings such as a curated list of shows. The admin page opens it through the host. Every extension answer gets `Content-Security-Policy: sandbox allow-scripts allow-forms` and loses `Set-Cookie`, so the page runs on an opaque origin; it calls its own routes with relative URLs, and `/admin/` refuses it. |
| `GET /settings/profile-map?profile=<key>` | Optional (`profile_map: true`): which of the extension account's own profiles a TV profile uses. Answer `{"options":[{"id","name","note"}],"picked":"","in_use":"<id>","by":"<why>","error":""}`. `options` are read live from the account, so a new profile appears by itself; `picked` is the saved choice ("" = none: that profile has no extension). The admin page draws one row per TV profile. |
| `PUT /settings/profile-map?profile=<key>` | Body `{"id":"<option id>"}`; `""` returns to none. Answer `{"saved":true}`. |

### Download: `download`

An extension that fetches media (a library manager, a cloud download service) lists
`download` in `capabilities` and adds `"download":{"kinds":["movie"|"episode"|"event"],"send":true|false}`
to its manifest (`send`: it takes a stream from another extension at `/download/send`).
The host parses it and lists the extension at `GET /downloads/extensions`.

Fields the app shows use neutral words: no protocol or service name.

| Call | Answer |
|---|---|
| `GET /download/item?tmdb=&imdb=&tvdb=&season=&episode=&event=` (the ids the app has) | `{"item":{"id","title","state":"missing\|queued\|downloading\|ready","has_file":bool}}` or 404 |
| `GET /download/releases?item=` | `{"releases":[{"id","title","size","quality","age_h","peers","source","rejected","reason"}]}`; `source` is an indexer's display name, may be empty |
| `POST /download/grab` `{"item","release"}` | `{"queued":true}` |
| `POST /download/send` `{"item","stream":<Stremio stream>}` (only if `send`) | `{"queued":true,"to":"display name"}` |
| `GET /download/queue?keys=a,b` (item ids or stream keys such as an infoHash) | `{"queue":[Entry]}` |
| `DELETE /download/queue/{key}` | Cancels. `{"ok":true}` |
| `DELETE /download/item/{item}?files=1` | Removes the item (and its files). |
| `POST /download/hook` | Webhook target for the extension's own backend. Answer `{"events":[{"item","state"}]}`. |

`Entry`: `{"key","item","title","percent","speed","eta_s","size","done","state":"queued|downloading|ready|failed|stuck","peers","cancel_in_s"}`.

Events: each event a hook answers is sent on `GET /events` as
`event: download` with the data `{"type":"download","extension","item","state"}`.
While a TV listens to `/events` the host also reads `GET /downloads` every 30 s
and sends the same event for each queue entry whose state changed since the
last read (the first read only learns states). A finished item that leaves a
queue sends nothing; the app asks the extension's `/download/item`.

## WebAssembly extensions

A WebAssembly extension is one `.wasm` file. It runs inside marquee-server on
[wazero](https://wazero.io) (through the [Extism](https://extism.org) SDK) with
no disk, no environment, no sockets: it reaches the world only through the
host functions below. Think of it as a game cartridge: the console decides
what it can touch.

### Exports

| Export | Does |
|---|---|
| `manifest` | Answers `GET /manifest`. Called once with every host function refused, before the extension is approved. |
| `handle` | Every other call. Input is the request as JSON: `{"method","op","path","query","profile","client","headers","body_b64"}`; output `{"status","headers","body_b64"}`. `op` and `path` are the HTTP route split at its first `/`, so the contract above is unchanged. |
| `tick` | Optional. Called every `tick_s` seconds (at least 60) for background work. Prefer the host's cache (below): it renews answers only when someone looks. |

The Go kit, [`sdk/extension`](../sdk/extension), turns these into a normal
`http.Handler`: an extension keeps its net/http handlers. See
[`examples/extension-example`](../examples/extension-example) (`wasm.go`). Build:

```sh
GOOS=wasip1 GOARCH=wasm go build -buildmode=c-shared -o example.wasm ./examples/extension-example
```

### Manifest additions

```json
{"allowed_hosts":["api.example.com","*.cdn.example.com"],
 "secrets":[{"id":"api_key","label":"API key","optional":true}],
 "tick_s":1800,
 "limits":{"memory_mb":64,"call_s":30}}
```

`allowed_hosts` are the only hosts `mq_http` reaches (`*.` matches any
sub-domain; names only, never addresses). `secrets` are the only names `mq_secret` answers: lower-case words joined by single `-` or `_`, and no two may differ only by `-` versus `_`. `limits` are
clamped to the host's ceilings (128 MB, 60 s); defaults 64 MB, 30 s. At most 4 instances of an extension run at once; more calls wait. A call that
runs out of memory or time answers `502 {"error":"extension failed"}` and the
instance is thrown away; other extensions are unaffected.

### Host functions

All in the `extism:host/user` namespace; each takes and returns one memory block.

| Function | In → out | Limits |
|---|---|---|
| `mq_http` | `{"method","url","headers","body_b64"}` → `{"status","headers","body_b64"}` or `{"error"}` | `https` only, host in `allowed_hosts` (redirects too), 20 MB answer, 30 s. Leaves from the server. |
| `mq_kv_get` / `mq_kv_set` / `mq_kv_delete` / `mq_kv_list` | key → value; `{"key","value"}` (value base64); key; prefix → `["key",…]` | Key 1–256 bytes, value 1 MB, 50 MB an extension. Kept in `<data>/extensions/<id>/kv.json`, mode 600. Per-profile data is a key convention: `p/<profile>/…`. |
| `mq_secret` | id → value (empty when unset or not declared) | Environment first, then the admin page. |
| `mq_history` | profile → `{"items":[{"series","season","episode","ms","duration_ms","finished","at"}]}`, newest first | The profile's history kept by the host (below). Read only. |
| `mq_log` | `{"level","msg"}` | Every URL in `msg` is cut to its host; lines over 2 KB are cut. Never log tokens. |

### Cache and history

The host keeps an extension's answers and its watch history, so an extension
needs no cache or history of its own.

- **Cache.** A `GET catalog/...` answer with `Cache-Control: max-age=N` is kept
  per profile in `<data>/extensions/<id>/cache/` (survives restarts; kept per
  extension version). The next look gets the kept copy at once; once it is older
  than N seconds (at most 7 days), the host asks the extension again in the
  background and keeps the new answer. Nothing runs on a timer. A `POST`, `PUT`
  or `DELETE` through the host for a profile (progress, settings) marks that
  profile's answers old; one with no profile marks every profile's. Answers
  over 8 MB are passed on but not kept.
- **History.** Every `POST /stream/progress` is kept per profile in
  `<data>/extensions/<id>/history.json` (last spot per `series`, 90% or more
  counts as `finished`, at most 2000 a profile), then passed on to the
  extension as before. A wasm extension reads it with `mq_history`.
- **Views.** A manifest's `views` (`[{"id","title","row"}]` for a kept row,
  `{"id","title","history":true}` for the history) puts the extension in the
  admin page's sidebar (Extensions > extension > profile, one tab per view).
  `GET /admin/extensions/views` lists them with the profiles that have
  something kept; `GET /admin/extensions/{id}/views/{view}?profile=` is one
  table. Both read only what the host keeps and never call the extension.

### Installing

On the admin page, Settings → Extensions: give a URL or a `file://` path, or
upload a file. The host reads the manifest and shows what the extension wants to
reach and read; Install makes it live with no restart. Update fetches the source
again; a version that asks for a host or secret not granted before needs a
second confirm, and so does an install from a different source than the installed version, or one that takes over the store and secrets a removed extension with the same id left. The version before is kept for one-step rollback. Turning a
extension off makes its routes answer 404. Compiled code is cached in
`<data>/extensions/.cache`, so a restart loads extensions quickly.

| Admin route | Does |
|---|---|
| `GET /admin/extensions` | `{"installed":[Entry],"extensions":[Status]}` |
| `POST /admin/extensions/check` | `{"source"}`, or the file as the body (`Content-Type: application/wasm`). Answers `{"staged","sha256","manifest","update_of","new_hosts","new_secrets","warnings"}`. |
| `POST /admin/extensions/install` | `{"staged","source","confirm_new"}`. 409 when an update asks for more, or `warnings` is not empty, and `confirm_new` is false. |
| `POST /admin/extensions/{id}/check` | Fetches the installed source again (an update). |
| `POST /admin/extensions/{id}/rollback` | Back to the version before. |
| `PUT /admin/extensions/{id}/enabled` | `{"enabled":bool}` |
| `DELETE /admin/extensions/{id}` | Removes the file; `?data=drop` also deletes its store and secrets. |
| `GET /admin/extensions/{id}/secrets`, `PUT …/secrets/{name}` | Which secrets are set and from where (never values); `{"value"}` sets one. |

### Browse, catalogs and HTTP extensions added by address

Settings → Extensions has two tabs. **Installed** is the list above. **Browse**
lists extensions from one or more **catalogs** and installs them:

- A catalog is a JSON file at a URL. The server ships with one default,
  `https://raw.githubusercontent.com/bchoor/marquee-extensions/main/catalog.json`.
  Add more, or remove any (Browse → Catalogs). A catalog may have a token for a
  private GitHub repo; the server sends it to GitHub hosts over https only, never
  shows it again and never logs it. Without a stored list the default is used;
  "Back to the default catalog" restores it.
- Browse fetches every catalog, merges the lists (the first catalog to list an id
  wins) and marks each extension Installed · up/down from the host's own status. A
  catalog that does not answer is named at the top; the others still show.
- Each row says what the extension does: **Play** (it lists `stream`, `catalog`,
  `signin` or `license`) and/or **Download**, and the kinds it covers.
- A catalog entry with a `wasm` URL installs through the normal flow (check, show
  what it asks for, Install). An entry without one is an HTTP service: start it
  (the entry's `run` hints), then **Add by address** with its base URL. The host
  reads `GET /manifest` there, takes the extension's `id` from it, registers it with
  no restart, and keeps it in `settings.json`, so it is back after a restart. It
  sits beside the extensions in `MARQUEE_EXTENSIONS`; an `id` already in use is
  refused, and one set in `MARQUEE_EXTENSIONS` wins and cannot be removed from the
  page. Remove only forgets the address; the service keeps running. The address
  must be a base URL with no login, query or `#`.

Catalog shape (`api` is 1; unknown fields are ignored):

```json
{"api":1,"extensions":[{
  "id":"example-dl","name":"Example download","description":"…",
  "kinds":["movie","episode"],"capabilities":["download"],"send":true,
  "env":["EXAMPLE_API_KEY"],"default_listen":":8100",
  "run":{"go":"go run …","docker":"docker build …"},
  "wasm":"https://…/extension.wasm"}]}
```

`wasm` is optional (an https URL of a WebAssembly extension); `version` is optional.

**Configure** is on each installed extension's row. A WebAssembly extension's declared
`secrets` get a password field each (stored as above; the environment variable
wins; values are never shown back). An extension that lists `settings` in
`capabilities` gets a form built from its `GET /settings` fields (`text`,
`secret`, `bool`, `list`); Save sends only the fields changed, to `PUT /settings`,
and a `secret` field's value is never passed to the page. An extension that lists
neither is set up through its own environment. **Test** calls the extension's
`GET /manifest` and, when it lists `download`, `GET /download/queue`, and shows
OK or the extension's error with every link cut to its host.

| Admin route | Does |
|---|---|
| `GET /admin/extensions/catalogs` | `{"catalogs":[{"url","host","has_token"}],"default":bool,"default_url"}` |
| `PUT /admin/extensions/catalogs` | `{"catalogs":[{"url","token"}]}` replaces the list (at most 10; a `token` left out keeps the stored one, `""` clears it); `{"reset":true}` restores the default. |
| `GET /admin/extensions/browse` | `{"catalogs":[{"url","host","ok","error","count"}],"extensions":[catalog entry + "catalog","installed","up","installed_kind","installed_version"]}` |
| `POST /admin/extensions/http` | `{"url"}`: registers an HTTP extension by base address, no restart. `DELETE /admin/extensions/{id}` removes one added this way. |
| `GET /admin/extensions/{id}/settings`, `PUT …/settings` | The extension's own form (secrets without values); `{"<field>": value}` saves. |
| `POST /admin/extensions/{id}/test` | `{"ok","steps":[{"name","ok","detail"}],"at"}` |

An extension may map each Marquee profile to a profile of its own account: the
host passes `profile`, and the extension keeps the mapping in its store.

## Fitting existing add-ons

The contract is meant to wrap existing add-ons, such as Kodi video add-ons, in a
bridge extension with no host change. Their sign-in maps to `device_code` or
`password`, their listings to paged `catalog` calls, their playback to `stream`
(manifest + licence URL + headers), and live channels to `live`.
