---
name: verify
description: Prove a change or bug fix in the running app on a TV emulator, ending in PASS, FAIL or NOT VERIFIED. Use before saying anything works, before merging, and when asked to verify or check a change.
---

# Verify a change in the running app

## Rules (any project)

1. **Start from the complaint** in the person's own words, or the claim made for the change. Before running
   anything, write the check: start screen, exact steps, the one thing that must be true on screen.
   Do not edit the check afterwards.
2. **Two builds:** *base* (without the change) and *change*. Same device, same data, same steps. Start each
   build, and each scenario, from a fresh copy of the device or a cleared cache: a cached answer hides the fault.
3. **Reproduce first.** If base does not show the complaint, the conditions are probably wrong: vary what you
   can (speed of input, a pause longer than any delay, order of steps, a fresh start, what was done before) and
   try again. Only then is it NOT VERIFIED, with what you tried listed.
4. **Forced conditions** (stand-in server, fake delay, temporary patch) go into both builds the same way.
   Report the mechanism as PASS or FAIL, and the real complaint as NOT VERIFIED.
5. **Walk the other screens** on both builds. Any difference the claim does not explain is a FAIL. One that
   follows from the same fix and harms nothing (a second stale thing gone too) is listed with why, not failed.
   If you cannot tie it to the diff, it is a FAIL.
6. **Could not build, run or see it? NOT VERIFIED.** A passing build, code reading or a log alone is never
   PASS.
7. **A claim about every moment** ("never", "at any time") needs a screen recording or a tight screenshot
   loop through that whole time. Step screenshots cannot show it.
8. **The screen thread only draws and animates.** Everything else runs off it: parsing, matching, sorting,
   regular expressions, files, network, and any work done once per item. Check both:
   - **Read the diff.** New work of that kind that can run on the screen thread is a FAIL, however fast it looks here.
   - **Time it with large data** (hundreds or thousands of items), base against change. A longer stall is a FAIL.
     A few items on a fast machine show nothing.
9. **Report:** one overall verdict for what you were asked, worst first: FAIL, then NOT VERIFIED, then PASS.
   A claim that names its forced condition can PASS: head it `PASS (forced); real complaint NOT VERIFIED`.
   Asked about the complaint itself, a forced run is NOT VERIFIED. A broken screen elsewhere makes it FAIL.
   Under the headline: the claim's verdict, each other difference, the check, before and after screenshots,
   the log lines that matter, and what was not covered. Screenshots that show a real account stay private:
   never in a PR or issue.

## Marquee

**Setup.** Build host, emulators and signed-in accounts are in `projects/marquee/verify-env.md` in the
maintainer's private operations repository. Without it, use any Android TV emulator with sample add-ons;
a complaint that depends on real add-ons is then NOT VERIFIED.

**The only signed-in account allowed is a throwaway copy of the signed-in Stremio emulator, looking only:** never
press Play, rate, edit My List or sign out, since those are saved to the account. Never use a Nuvio profile.

**Build** each side: `./gradlew assembleFullDebug`
(`app/build/outputs/apk/full/debug/app-full-debug.apk`).

**Given APKs instead of source,** take `tools/screens/` from the branch that carries this skill (`main` once
merged).

**Install** on the emulator: `adb install -r APK`. On a signed-in emulator copy whose app was signed with
another key, use `tools/screens/swap-build.sh <serial> APK` (keeps the sign-in).

**Never uninstall or wipe on a real TV.** If a TV refuses a build for its signature (the Dev app too),
stop and say so. No TV step is required for a verdict.

**Walk and check**, once per build, on an emulator nobody else is using:

```
GUARD=1 OUT=out/base ADB_SERIAL=<serial> tools/screens/capture.sh tools/screens/verify-walk.txt
```

It saves a screenshot and a view tree per step. Then run your own check as a second step file (keys, `AT:`,
`TEXT:` / `NOTEXT:` / `FOCUS:` are listed at the top of `capture.sh`).

- **`GUARD=1` always on a signed-in account.** Each `OK` needs an `AT:<Activity>/<focus>` right before it. A
  `STOPPED` line means the walk was not where it thought: look at `stopped.png`, fix the steps, start again.
- **Look at every screenshot**, base beside change. A step that ran is not a step that passed.
- **Type as a person does,** one `TYPE:` per letter. Letters on one step line are 1 to 2 s apart, each on its
  own step about 5 s. Put a `WAIT` where the person pauses; it must outlast a delay for that search to finish.
- **Wait for the screen**, not the keys: add `WAIT`, `AT:` or `READY:<text>`.
- **Record** every-moment claims: `adb shell screenrecord --time-limit 60 /sdcard/v.mp4` in the background while
  the steps run, then `adb pull` it and look through the frames.
- **Log:** `adb shell cat /sdcard/Android/data/dev.icaruslab.marquee/files/logs/marquee.log` (`docs/logs.md`).
  Look for `search "<words>": <source> gave <n> in <ms> ms`. Not every build writes it, whatever its version.

**Screen thread** (rule 8), for every change to app code, on a blank emulator (it uninstalls the app):

```
BASE_APK=<base.apk> APK=<change.apk> ADB_SERIAL=<serial> tools/screens/mainthread.sh
```

It opens a film with 1,000 stand-in sources three times per build and compares the longest screen-thread stall
and the total busy time. Exit 0 PASS, 1 FAIL (the log lines name the code), 2 NOT VERIFIED. `SOURCES=` changes
the count. It times only the title page: a change to another screen needs its own large-data run, or say that
screen was not timed.

How criteria are written and judged: `REVIEW.md`, "How a change is proven".
