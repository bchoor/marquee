# The app's log file

Marquee keeps its own log on the device (`LogFile.kt`, started in `MarqueeApp.onCreate`), on debug and release builds.

- How: all code logs through [Timber](https://github.com/JakeWharton/Timber): `Timber.tag("MarqueeX").i("...")` (never `android.util.Log`). `LogFile.init` plants two trees: one prints to logcat as before, one writes the file. Both do the same filtering.
- Where: `/sdcard/Android/data/dev.icaruslab.marquee/files/logs/` (`marquee.log`, the newest, and `marquee.log.1` to `.4`).
- Format: `MM-dd HH:mm:ss.SSS pid tid L tag: message` (L is V, D, I, W or E), with the stack trace after a line that carries an exception.
- Writing: lines go on a queue and one daemon thread (`LogFile`) writes them in batches, so logging never waits for the disk. A full queue (20 000 lines) drops lines rather than block.
- Size: 5 files of 1 MB at most. Before a write would take `marquee.log` past 1 MB, `.4` is deleted, `.3` to `.4`, `.2` to `.3`, `.1` to `.2`, `marquee.log` to `.1`, and a new `marquee.log` starts. The oldest lines go. The files are on the TV's storage, so they survive crashes and reboots.
- A crash adds `FATAL EXCEPTION in <thread>` and the stack trace straight to the file (with the lines still queued before it, synced to disk) before the app dies.
- Always logged, release builds too: `start v<version>`, `screen <Name> open/close`, playback start (title and the source's host only), stop and player error, and every info, warning and error line. Never a stream address or key (log `LogFile.host(url)`, not the url).
- Debug logging (Settings, App, "Debug logging"): off, the debug and verbose lines are dropped, from the file and from logcat; on, they are kept. It is off by default on release builds and on by default on debug builds, so the emulator checks and `MainWatch` (`tools/screens/smooth.sh`) read what they always did. Code that is only for a bug hunt logs with `.d(...)` and, where building the text costs something, guards it with `if (LogFile.debugLogging)`. Turning the switch logs `debug logging on` or `off`.
- Pull it: `tools/logs/pull.sh <adb serial> [package]` copies the folder to `./logs/<serial>-<time>/` and lists the files.
- Debug-only test hooks (HomeActivity intent extras): `testLogFill` (MB of lines), `testCrash` (true), `testDebugLogging` (true or false: sets the switch) and `testDebugLine` (true: logs one debug line, `debug probe`).
- Tests that read logcat filter on `Tag:D` (not `:I`), since the lines that used to be gated by `BuildConfig.DEBUG` are debug level now.

## Diagnostics reports (full build only)

`Diagnostics.kt` posts a report (`LogReport.kt`) to the drop box in `reports/`. "Send diagnostics" (Settings, App) is off until the viewer turns it on or answers Yes at the first failure they can see; the question never shows over a video. With it on, each new kind of failure sends once per app version: a player error, a preview picture failure, a crash (on the next start) or a caught error (`LogFile.failed`). "Send now" sends any time. A report holds the device, what failed and why, the steps just before it and one line about earlier times. It takes only the tags listed in `LogReport.kt`, with titles and addresses removed.
