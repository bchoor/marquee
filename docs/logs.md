# The app's log file

Marquee keeps its own log on the device (`LogFile.kt`, started first in `MarqueeApp.onCreate`), on debug and release builds.

- Where: `/sdcard/Android/data/com.bchoor.marquee/files/logs/` (`marquee.log`, the newest, and `marquee.log.1` to `.4`).
- Size: 5 files of 1 MB at most; the oldest lines are dropped. It is Android's own `logcat` for this app's process, so it survives crashes and reboots.
- A crash adds a `FATAL <thread>: <stack trace>` line straight to the file before the app dies.
- Release builds log: `start v<version>`, `screen <Name> open/close`, and playback start (title and the source's host only), stop and player error. Never a stream address or key.
- Pull it: `tools/logs/pull.sh <adb serial> [package]` copies the folder to `./logs/<serial>-<time>/` and lists the files.
- Debug-only test hooks (HomeActivity intent extras): `testLogFill` (MB of lines) and `testCrash` (true).
