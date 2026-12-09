# Review and testing

What a Marquee change must pass before it is handed to the release thread.

## The rule

- **No test runs longer than 2 minutes.** A test is one run: install the APK, start the app, walk its steps, save screenshots, give a pass or fail. A hard 120 s timeout kills a run that goes over, and that counts as a fail. A test that can't fit is split, never given more time.
- **Test only the success criteria.** Each test proves one agreed criterion, nothing around it. Walking screens that already work hides the one that doesn't.
- **Big change, full walk, still 2 minutes each.** The full walk is split into area tests that run side by side, each under 2 minutes.
- **The Fire TV Cube is the release smoke check only**: the release installs, opens and doesn't crash. No feature testing on the Cube or the Sony.

## How every PR is done (Bikram, 2026-11-29, standing rule)

1. **Scope.** The thread writes the requirements for the PR: what it does, and what it leaves out.
2. **Success criteria.** Before building, the thread writes numbered criteria. Each one is a single pass/fail check on the TV that maps to a requirement. It sends them to the coordinator.
3. **Criteria review.** The coordinator confirms the criteria cover the requirements, no more and no less. No building until they are confirmed.
4. **Build.**
5. **Test only the criteria.** One test per criterion, nothing else (see below). Any check outside the criteria is a breach; the coordinator calls it out at once.
6. **Completion review.** The thread sends each criterion with its result. The coordinator confirms the tests prove it is done before the PR is handed to the release thread.
7. **Merge.** Once the coordinator has confirmed completion and CI is green, the PR is merged.

**No testing outside the criteria, ever.** A thread never runs a check, test or walk that is not one of its agreed criteria.

**Scope creep** is allowed only when Bikram approves it, on a decision card. New work then gets its own criteria and goes back through step 3.

**Equal accountability.** The thread and the coordinator are both responsible for the work moving; neither waits on the other. The coordinator tracks every thread and enforces this process. A thread with no answer from the coordinator follows up, again and firmly. If it is still stuck, it escalates to Bikram with a decision card. No work sits idle.

## One test per criterion

Each criterion goes in the PR, and in the reply, as four lines:

1. **Criterion:** one sentence, in what the TV does. Example: "On Browse, Down from the first row moves to the second row."
2. **Test:** the start screen, the exact keys, and the one result that must be true. Example: `Discover, Browse focused` → `DOWN` → focus is on a poster in row 2.
3. **Before:** the test run on the build without the change fails. A test that passes without the change proves nothing.
4. **After:** the same test passes on the change. Attach the one screenshot of that moment.

Rules for the test:
- The result is a check the script passes or fails (`FOCUS:`, text on screen, a view there or gone), not a screenshot to look over.
- Only the keys that reach the criterion. No walk through other screens, no "while I'm here".
- A visual criterion lists, item by item, what changed against the mock-up, and compares only that screen.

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
- This saves the 77 s of download and boot; the walk changes below save the rest. Tests never boot or reboot it. Between tests the app's data is cleared (`pm clear dev.icaruslab.marquee`), so every test starts clean.
- Fallback while no runner exists: GitHub's runner with the emulator started from a saved snapshot instead of a cold boot. Measure that boot before relying on it.

### 2. Build once, install only the APK

- Gradle builds with its cache (incremental), as today.
- The test only runs `adb install -r` of the new debug APK. No emulator setup, no ffmpeg install, unless that test needs it (the scrub card).

### 3. Run only the criteria tests

- Each criterion test is a short steps file (for example `tools/screens/tests/browse-down.txt`), run on its own.
- `tools/screens/steps.txt`, the full walk, is split into area files. It runs only for a big change (shared parts in `Ui.kt`, the page frame, navigation), with areas side by side, each under 2 minutes.

### 4. Wait for the screen, not the clock

- Replace fixed `WAIT` sleeps with "wait until": poll until the expected view is on screen (or a `Marquee` log line says the page is ready), checked every half second, giving up after 15 s.
- One app start per area test, not one per group of steps.
- Take a screenshot and view tree only for steps that check something or that the reviewer compares with the mock-up.

### 5. What runs when

| Change | Test | Budget |
|---|---|---|
| Small fix or tweak | Only the tests for its criteria (before fails, after passes), in the emulator | 2 min each |
| Big change (new screen, shared parts, navigation) | Every area, side by side, plus mock-up comparison | 2 min per area |
| Follow-up to a passed change | Only the follow-up's own criteria | 2 min each |
| Release | Cube smoke check: install, open, no crash | 2 min |

A small change that passed its criteria goes straight to the release thread. No full walk is re-run for it.

## Review checks (blocking)

- The coordinator confirmed the criteria before the build, and the completion after it.
- The PR has the four lines (Criterion, Test, Before, After) for each criterion, and no other tests.
- Each test failed before the change, passes after it, and finished inside 2 minutes.
- Any scope beyond the criteria has Bikram's approval on a decision card.
- For visual changes: the changed screen matches the approved mock-up, item by item.
- The alignment gate (`tools/screens/align.py`) passes on the screens that ran.
- No colour is typed outside `Ui.kt`.

## Status

CI is lint and build only (Bikram, 2026-12-03): `.github/workflows/check.yml` runs on every PR. Tests run on the Mac mini emulators; Screens, Test, Playback and the single emulator checks start only by hand.
