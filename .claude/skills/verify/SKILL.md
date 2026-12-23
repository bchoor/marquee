---
name: verify
description: Prove a change or bug fix in the running app on a TV emulator, ending in PASS, FAIL or NOT VERIFIED. Use before saying anything works, before merging, and when asked to verify or check a change.
---

# Verify a change in the running app

## Rules (any project)

1. **Start from the complaint** in the person's own words, or the claim made for the change. Before running
   anything, write the check: start screen, exact steps, the one thing that must be true on screen.
   Do not edit the check afterwards.
2. **Two builds:** *base* (without the change) and *change*. Same device, same data, same steps.
3. **Base must show the complaint.** If it does not, the verdict is NOT VERIFIED.
4. **Forced conditions** (stand-in server, fake delay, temporary patch) go into both builds the same way.
   Report the mechanism as PASS or FAIL, and the real complaint as NOT VERIFIED.
5. **Walk the other screens** on both builds. Any difference the claim does not explain is a FAIL.
6. **Could not build, run or see it? NOT VERIFIED.** A passing build, code reading or a log alone is never
   PASS.
7. **Report:** one verdict per claim, the check, before and after screenshots, the log lines that matter,
   and what was not covered. Screenshots that show a real account stay private: never in a PR or issue.

## Marquee

**Setup.** Build host, emulators and signed-in accounts are in `projects/marquee/verify-env.md` in the
maintainer's private operations repository. Without it, use any Android TV emulator with sample add-ons;
a complaint that depends on real add-ons is then NOT VERIFIED.

**On a signed-in account only look:** never press Play, rate, edit My List or sign out, since those are saved
to the account.

**Build** each side: `./gradlew assembleFullDebug`
(`app/build/outputs/apk/full/debug/app-full-debug.apk`).

**Install** on the emulator: `adb install -r APK`. On a signed-in emulator copy whose app was signed with
another key, use `tools/screens/swap-build.sh <serial> APK` (keeps the sign-in).

**Never uninstall or wipe on a real TV.** If a TV refuses a build for its signature (the Dev app too),
stop and say so. No TV step is required for a verdict.

**Walk and check**, once per build:

```
OUT=out/base ADB_SERIAL=<serial> tools/screens/capture.sh tools/screens/verify-walk.txt
```

It saves a screenshot and a view tree per step. Then run your own check as a second step file (keys and
`TEXT:` / `NOTEXT:` / `FOCUS:` are listed at the top of `capture.sh`).

- **Look at every screenshot**, base beside change. A step that ran is not a step that passed.
- **Type as a person does:** one `TYPE:` step per letter. A whole word at once skips the searches in between.
- **Wait for the screen**, not the keys: add `WAIT` or `READY:<text>`.
- **Log:** `adb shell cat /sdcard/Android/data/dev.icaruslab.marquee/files/logs/marquee.log` (`docs/logs.md`);
  each search writes `search "<words>": <source> gave <n> in <ms> ms`.

How criteria are written and judged: `REVIEW.md`, "How a change is proven".
