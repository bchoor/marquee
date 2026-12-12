# verify-video

Records a captioned video of the app on a TV emulator, from a plain steps file. Use it when a change needs to be seen, not only checked: a reviewer watches the remote presses and the screen they produce, with a caption naming each step.

```
tools/verify-video/verify-video.sh STEPS OUT.mp4 [APK]
```

It claims an emulator from the emulator broker, installs `APK` when given (the debug APK from `./gradlew assembleFullDebug`), records the screen while it replays the steps, burns each caption into the video, then releases the emulator. The emulator is released even when a step fails.

## Environment

| Variable | What |
|---|---|
| `BROKER_URL` | The emulator broker (`/claim`, `/status`, `/heartbeat`, `/release`). Required. |
| `ADB_SERVER_SOCKET` | The adb server that sees the broker's emulators, e.g. `tcp:<host>:<port>`. Required. |
| `ADB` | adb binary (default `adb`). |
| `SNAPSHOT` | Snapshot to claim (default `clean`: no app installed, so the debug APK installs). |
| `PKG` | Package to uninstall before installing (default the app's id). |
| `LIMIT` | Longest recording in seconds (default 170; the emulator's screenrecord stops at 180). |
| `KEY_GAP` | Seconds between keys in a `key` step (default 0.3). |

Needs `curl`, `python3`, `ffmpeg` with `drawtext`, and a bold font (`fc-match`).

## Steps file

One step per line; `#` starts a comment.

| Step | What it does |
|---|---|
| `caption TEXT` | Shows TEXT at the bottom of the video from now until the next caption. |
| `key K...` | Presses keys one by one: `up down left right ok back del home`, or a key code number. |
| `keys K...` | Presses keys in one go (fast; for clearing a box with `del`). |
| `text WORDS` | Types WORDS into the focused box. |
| `wait S` | Waits S seconds (decimals allowed). |
| `start COMPONENT [extras]` | `am start` a page, e.g. `dev.icaruslab.marquee/.marquee.HomeActivity --es testSkin modern`. |
| `shell CMD` | Any `adb shell` command. |

Examples: `steps/search.txt` (Modern Search: typing, results, tabs) and `steps/discover.txt` (Modern Discover: filter tokens).

## Notes

- Caption times are taken from the clock running the script, so they can be a few hundred ms off the picture.
- A screen that does not change adds no frames, so the video can be shorter than the steps' total time.
- The debug build without an account uses the sample add-ons and one real catalog, so some pictures may be blank.
