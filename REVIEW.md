# Review and testing

What a Marquee change must pass before it is handed to the release thread.

## The rule

- **No test runs longer than 2 minutes.** A test is one run: install the APK, start the app, walk its steps, save screenshots, give a pass or fail. A hard 120 s timeout kills a run that goes over, and that counts as a fail. A test that can't fit is split, never given more time.
- **Small change, small test.** Run only the screens and flows the change touches. A fix in Sources runs the Sources steps, not Home, Live TV and the player.
- **Big change, full walk, still 2 minutes each.** The full walk is split into area tests that run side by side, each under 2 minutes.
- **The Fire TV Cube is the release smoke check only**: the release installs, opens and doesn't crash. No feature testing on the Cube or the Sony.

## Why today's run takes 25 minutes

Measured on Screens run 46209405629 (2026-11-29):

| Part | Time |
|---|---|
| Debug APK build | 58 s |
| Download SDK, emulator and TV system image | 49 s |
| Emulator boot (create AVD to boot complete) | 28 s |
| Install APK, set animations | 11 s |
| **Walk the screens (90 screenshots)** | **20 min 30 s** |
| Scrub card (30 s of it makes the test film) | 69 s |

Source: the job log timestamps of the "Walk every screen" step (23 min 9 s in all).

The emulator is not the problem: download and boot take 77 s. The walk is:
- 90 screens in one run, one after another.
- 733 s (12 min) of fixed `WAIT` sleeps in `tools/screens/steps.txt`, mostly `START WAIT20` (20 restarts of the app, 20 s each).
- A screenshot and a view-tree dump after every step, even where nothing is checked.

## How each test stays under 2 minutes

### 1. A warm emulator that stays up

- One Android TV emulator (API 31, `tv_1080p`, 1920x1080 at 320 dpi) runs all the time, already booted, on a self-hosted runner with KVM. Candidate: a beelink LXC with `/dev/kvm` passed through (not yet checked that the CT can use KVM).
- This saves the 77 s of download and boot; the walk changes below save the rest. Tests never boot or reboot it. Between tests the app's data is cleared (`pm clear com.bchoor.marquee`), so every test starts clean.
- Fallback while no runner exists: GitHub's runner with the emulator started from a saved snapshot instead of a cold boot. Measure that boot before relying on it.

### 2. Build once, install only the APK

- Gradle builds with its cache (incremental), as today.
- The test only runs `adb install -r` of the new debug APK. No emulator setup, no ffmpeg install, unless that test needs it (the scrub card).

### 3. Steps split by area

- `tools/screens/steps.txt` becomes one file per area, for example `home`, `search`, `discover`, `movie`, `sources`, `show`, `collections`, `settings`, `live-tv`, `player`, and the `nav-*` transitions grouped by page.
- Each area file fits in 2 minutes. When one grows past that, split it.
- The PR says which areas it touches. Those area tests run. Nothing else.
- A change to shared parts (`Ui.kt`, the page frame, navigation) is a big change: all areas run, side by side.

### 4. Wait for the screen, not the clock

- Replace fixed `WAIT` sleeps with "wait until": poll until the expected view is on screen (or a `Marquee` log line says the page is ready), checked every half second, giving up after 15 s.
- One app start per area test, not one per group of steps.
- Take a screenshot and view tree only for steps that check something or that the reviewer compares with the mock-up.

### 5. What runs when

| Change | Test | Budget |
|---|---|---|
| Small fix or tweak (one screen, one flow) | Only that area's steps, in the emulator | 2 min |
| Big change (new screen, shared parts, navigation) | Every area, side by side, plus mock-up comparison | 2 min per area |
| Follow-up to a passed change | Only the step that changed | 2 min |
| Release | Cube smoke check: install, open, no crash | 2 min |

A small change that passed its area test goes straight to the release thread. No full walk is re-run for it.

## Review checks (blocking)

- The area tests for the change are green and finished inside 2 minutes.
- For UI changes: the screenshots of the touched screens match the approved mock-up.
- The alignment gate (`tools/screens/align.py`) passes on the screens that ran.
- No colour is typed outside `Ui.kt`.

## Status

This is the spec. `.github/workflows/screens.yml` still runs the 25-minute full walk until Bikram approves the change to CI.
