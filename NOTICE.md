# Marquee: copyright and licences

Copyright (C) 2026 bchoor

Marquee is one repository with two parts: the Android TV app (repository root) and marquee-server (`server/`).

| Code | Licence | Text |
|---|---|---|
| Marquee's own code: the app (Home, Search, Discover, title pages, Settings, sources, the sound converter `TvAudioSink` and `native/ffmpeg`, the stats panel, the build) and marquee-server (`server/`) | AGPL-3.0-or-later | [LICENSES/AGPL-3.0-or-later.txt](LICENSES/AGPL-3.0-or-later.txt) |
| The player that came from dx.bi: `PlayerActivity`, `PlayerControls`, `SoundMode`, `PictureZoom`, `PlaybackBus`, `PhoneHooks`, `Phone`, `SeekLine`, `DelayedText`, the player layout and its drawables | GPL-3.0-or-later | [LICENSES/GPL-3.0-or-later.txt](LICENSES/GPL-3.0-or-later.txt) |

[REUSE.toml](REUSE.toml) lists exactly which file is under which licence.

**The app and the server as distributed** are under the GNU Affero General Public License, version 3 or later ([LICENSE](LICENSE)).
GPL-3.0 section 13 permits combining the GPL-3.0 player files with AGPL-3.0 code into one work: those files stay under
GPL-3.0-or-later, and the AGPL's network-interaction terms (its section 13) apply to the combination.
Anyone may use, change and share Marquee, including commercially, under those terms; anyone who runs a changed
version for others over a network must offer them its source.

Earlier versions of Marquee's own files stay available under the licence they were published with: Apache-2.0
before 2026-11-28, PolyForm Noncommercial 1.0.0 from 2026-11-28 until 2026-12-02.

Copyright (C) 2026 bchoor (https://github.com/bchoor/marquee)

Marquee is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.

## Built on dx.bi

Marquee is derived from [dx.bi](https://github.com/notdxbi/dxbi-stremio) (dx.bi TV's Android code).
That code is Copyright (C) 2026 dx.bi and is used under GPL-3.0-or-later. dx.bi's own notice
credits further parts of that code:

- Viewer sync, the FFmpeg audio decoder set-up and parts of dx.bi TV's Home loading come from
  [Nathflix](https://github.com/Lavagnou/dxbi-stremio-android) by Lavagnou (GPL-3.0).
- The FFmpeg decoder was [Jellyfin's build](https://github.com/jellyfin/jellyfin-androidx-media) of
  Media3's FFmpeg extension. Marquee now builds that extension itself (see below).

"dx.bi" and its logo identify that project, not this one. Marquee is not made or endorsed by dx.bi.

## Parts by others (keep their own licences)

- [Media3 / ExoPlayer](https://github.com/androidx/media), AndroidX, [OkHttp](https://github.com/square/okhttp),
  [Coil](https://github.com/coil-kt/coil), [ZXing](https://github.com/zxing/zxing) and Kotlin coroutines:
  Apache 2.0.
- [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor): GPL-3.0.
- [FFmpeg](https://ffmpeg.org) (built by `native/ffmpeg/build.sh` with only the DTS and TrueHD decoders and the ac3
  encoder): LGPL-2.1-or-later.
- Media3's FFmpeg extension, copied unchanged apart from one dropped annotation from
  [androidx/media 1.5.1](https://github.com/androidx/media/tree/1.5.1/libraries/decoder_ffmpeg)
  (`app/src/main/java/androidx/media3/decoder/ffmpeg/`, `native/ffmpeg/ffmpeg_jni.cc`): Apache 2.0,
  Copyright The Android Open Source Project.
- [Space Grotesk](https://github.com/floriankarsten/space-grotesk) Bold (`res/font/space_grotesk_bold.ttf`): SIL Open Font License 1.1.
- marquee-server's container image (`server/Dockerfile`): Debian bookworm base packages, under their own licences.
- marquee-server's admin page (`server/ui/`) bundles React, TanStack Query, TanStack Router and @columenlabs/lumen-ui: MIT.
