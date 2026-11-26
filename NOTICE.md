# Marquee: copyright and licences

Copyright (C) 2026 bchoor

Marquee has two kinds of code, under two licences:

| Code | Licence | Text |
|---|---|---|
| Marquee's own code: Home, Search, Discover, title pages, Settings, Emby, Trakt, TMDB and OMDb, source ranking, the sound converter (`TvAudioSink`, `native/ac3enc`), the stats panel, and the build | Apache-2.0 | [LICENSES/Apache-2.0.txt](LICENSES/Apache-2.0.txt) |
| The player that came from dx.bi: `PlayerActivity`, `PlayerControls`, `SoundMode`, `PictureZoom`, `PlaybackBus`, `PhoneHooks`, `Phone`, `SeekLine`, `DelayedText`, the player layout and its drawables | GPL-3.0-or-later | [LICENSES/GPL-3.0-or-later.txt](LICENSES/GPL-3.0-or-later.txt) |

[REUSE.toml](REUSE.toml) lists exactly which file is under which licence.

**The app as a whole** (the APK and every release) contains GPL-3.0 code, so it is distributed under
GPL-3.0-or-later ([LICENSE](LICENSE)). Apache-2.0 is compatible with GPL-3.0, so the Apache-2.0 files can be
used on their own under Apache-2.0, or as part of the app under GPL-3.0.

Marquee is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.

## Built on dx.bi

Marquee is derived from [dx.bi](https://github.com/notdxbi/dxbi-stremio) (dx.bi TV's Android code).
That code is Copyright (C) 2026 dx.bi and is used under GPL-3.0-or-later. dx.bi's own notice
credits further parts of that code:

- Viewer sync, the FFmpeg audio decoder set-up and parts of dx.bi TV's Home loading come from
  [Nathflix](https://github.com/Lavagnou/dxbi-stremio-android) by Lavagnou (GPL-3.0).
- The FFmpeg decoder is [Jellyfin's build](https://github.com/jellyfin/jellyfin-androidx-media) of
  Media3's FFmpeg extension.

"dx.bi" and its logo identify that project, not this one. Marquee is not made or endorsed by dx.bi.

## Parts by others (keep their own licences)

- [Media3 / ExoPlayer](https://github.com/androidx/media), AndroidX, [OkHttp](https://github.com/square/okhttp),
  [Coil](https://github.com/coil-kt/coil), [ZXing](https://github.com/zxing/zxing) and Kotlin coroutines:
  Apache 2.0.
- [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor): GPL-3.0.
- [FFmpeg](https://ffmpeg.org) (the ac3 encoder in `native/ac3enc`, and the audio decoder): LGPL-2.1-or-later.
- [Space Grotesk](https://github.com/floriankarsten/space-grotesk) Bold (`res/font/space_grotesk_bold.ttf`): SIL Open Font License 1.1.
