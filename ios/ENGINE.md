# Single-engine experiment

This branch builds a separate sample app. Use bash ios/engine.sh from the
repository root. It builds unsigned simulator and generic iOS targets,
measures their app bundles and runs only on a fresh simulator. It never
installs on a phone. Retain the logs, size report and three screenshots.
A local simulator run with the -engine-smoke argument opens the bundled
MP4, HLS playlist and MKV directly. Each must advance with configured video
output and audio. For MP4 and MKV the probe also checks two audio IDs,
subtitle off and on, exact seek and temporary speed restoration. Inspect
the screenshots for real frames. Verify sound and legible captions by ear
and eye. Hardware decoding requires a physical test and hwdec-current.
No Picture in Picture or HDR claim.

On the same synthetic simulator, launch the probe without -engine-smoke
and with -synthetic-store to use the offline library. Select the sample
profile with PIN 1234 and open Signal. Both rows open bundled media only.
Check close and resume, languages across relaunch, VoiceOver, speed changes,
double taps, gesture cancellation, landscape and Stats for Nerds. The plain
system Slider is an engine test control. The final timeline is undecided.
No custom timeline gestures are installed. The generic device target
excludes the library and runs only the three local tests.

## Package review

The pin is MPVKit 1.1.1, revision a92e5605ec66108cb9d11ec8e5d9165feba0b255.
The default LGPL product uses compiled libmpv, FFmpeg, subtitle and graphics
dependencies. The release archive sizes of its 29 non-GPL-variant iOS
dependencies total about 431 MiB across architectures and platforms. The
installed size is measured separately. Review notices, licenses and
relinking obligations before distribution. The project warns of infrequent
maintenance and patched Metal support. The probe uses gpu-next with
MoltenVK and requests VideoToolbox. Simulator performance is inconclusive.
Keep validation enabled. Report rendering failures and stop on crashes.

The pinned package has no built-in player timeline. A separate inspection
of KSPlayer at ab4c4fc5c1a40e11079de42d0b889dc936014dff found a full-track
zero-distance drag in KSPlayerUI PlayerSlider. Its bundled core lacks an
iOS device slice. Neither that package nor a custom slider is included.

The simulator runner passes -await-screenshot. After playback advances
the probe pauses each sample until the runner saves a nonempty screenshot
and acknowledges it. Missing acknowledgement fails the phase after 30 seconds.
Verify all three CAPTURED lines and visually inspect all three images.
Manual launches and device experiments have no screenshot dependency.
