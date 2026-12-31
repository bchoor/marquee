# Marquee: copyright and licences

Copyright (C) 2026 bchoor

Marquee is one repository with two parts: the Android TV app (repository root) and marquee-server (`server/`).

| Code | Licence | Text |
|---|---|---|
| Marquee's own code: the app (Home, Search, Discover, title pages, Settings, sources, the player, the sound converter `TvAudioSink` and `native/ffmpeg`, the stats panel, the build) and marquee-server (`server/`) | GPL-3.0-or-later | [LICENSES/GPL-3.0-or-later.txt](LICENSES/GPL-3.0-or-later.txt) |

[REUSE.toml](REUSE.toml) lists exactly which file is under which licence.

**The app and the server as distributed** are under the GNU General Public License, version 3 or later ([LICENSE](LICENSE)),
Anyone may use, change and share Marquee, including commercially, under
those terms; anyone who distributes a changed version must offer its source under the same licence.

Earlier versions of Marquee's own files stay available under the licence they were published with: Apache-2.0
before 2026-11-28, PolyForm Noncommercial 1.0.0 from 2026-11-28 until 2026-12-03.

Copyright (C) 2026 bchoor (https://github.com/bchoor/marquee)

Marquee is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.

## Parts by others (keep their own licences)

- [Media3 / ExoPlayer](https://github.com/androidx/media), AndroidX, [OkHttp](https://github.com/square/okhttp),
  [Coil](https://github.com/coil-kt/coil), [ZXing](https://github.com/zxing/zxing) and Kotlin coroutines:
  Apache 2.0.
- [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor): GPL-3.0.
- [FFmpeg](https://ffmpeg.org) (built by `native/ffmpeg/build.sh` with only the DTS, TrueHD, H.264 and HEVC decoders and the ac3
  encoder): LGPL-2.1-or-later.
- Media3's FFmpeg extension, copied unchanged apart from one dropped annotation from
  [androidx/media 1.5.1](https://github.com/androidx/media/tree/1.5.1/libraries/decoder_ffmpeg)
  (`app/src/main/java/androidx/media3/decoder/ffmpeg/`, `native/ffmpeg/ffmpeg_jni.cc`): Apache 2.0,
  Copyright The Android Open Source Project.
- [Space Grotesk](https://github.com/floriankarsten/space-grotesk) Bold (`res/font/space_grotesk_bold.ttf`): SIL Open Font License 1.1.
- [Space Grotesk](https://github.com/floriankarsten/space-grotesk) and [Inter](https://github.com/rsms/inter) web fonts for the website (`site/fonts/`, Latin subset from fontsource): SIL Open Font License 1.1.
- marquee-server's container image (`server/Dockerfile`): Debian bookworm base packages, under their own licences.
- marquee-server's admin page (`server/ui/`) bundles React, TanStack Query, TanStack Router and @columenlabs/lumen-ui: MIT.
- iOS MediaRoots.pem is the unmodified [curl Mozilla CA extract](https://curl.se/docs/caextract.html) of December 3, 2026. Mozilla contributors, [MPL 2.0](LICENSES/MPL-2.0.txt). The PEM is distributed in source form with the app.
