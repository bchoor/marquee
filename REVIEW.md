# Review and testing

What a change must pass before it merges. Reviewers (people or agents) read `AGENTS.md` first.

## What review looks for, first

**Exception rules. Reject them.** A change is wrong if it fixes one case instead of the mechanism behind it. Look for:

- a branch on a name, id, title, file, device model or provider (`if (x == "...")`);
- a list of special cases, a per-source switch, a one-off override or a "just for this" flag;
- a label, name or data patch inside the app for something a source got wrong (fix it at the source);
- code that names a provider instead of handling add-ons and extensions by capability;
- a fix that makes one repro pass while the cause is still in the code.

Ask: "What is the general rule, and would this fix still hold for the next file, title or provider?" If the answer is no, send it back with the general mechanism to fix instead. Do not accept an exception because it is small or urgent.

## Also blocking

- **No proven cause.** The PR does not name the file and line where the problem starts. A screen fix needs an emulator recording of the problem first.
- **Main thread work.** Fetching, parsing or per-item work (matching, sorting, regular expressions) on the main thread; `notifyDataSetChanged()` or a whole-range change; slow work in a focus listener; `Api.get` instead of `Api.read`.
- **UI bypasses.** Raw views or scrollers instead of the `Ui.kt` kit; a colour typed outside `Ui.kt` or a skin's `Tokens.kt`; a skin that reaches outside its own folder or a skin part copied instead of shared; text that changes on focus without `reserve = true`.
- **Size.** New code where deleting or reusing would do; a new dependency without a stated reason.
- **Secrets and logs.** A key or token in the diff; a stream URL in a log line.
- **Unit tests.** Any test file or harness.
- **Public text.** A PR, issue or note with a private address, host name, e-mail, key, provider name, assistant line or session link (`tools/text-guard.sh`). The PR has no attribution footer and carries one label.
- **Faked checks.** A check that was changed to pass, or not run on the real build.

## How a change is proven

Tests are runs on an emulator, not unit tests.

1. **Requirements.** A numbered list of what the change must do, and what it leaves out.
2. **One check per requirement.** Each is a single pass or fail, written before building, and not changed afterwards. Four lines:
   - **Criterion:** one sentence, what the TV does.
   - **Test:** the start screen, the exact keys, the one result that must be true.
   - **Before:** the test fails on the build without the change.
   - **After:** the same test passes on the change, with one screenshot of that moment.
3. **Real device state.** The test drives the app by remote keys and reads what is on screen or in the log. It does not read a screenshot by eye. Use stand-in servers; the one exception is a throwaway copy of the signed-in Stremio emulator, looking only and never a Nuvio profile, as the `verify` skill says.
4. **Raw output kept.** Keep the run's output with the PR. An honest FAIL is fine and gets fixed. A faked or edited check is never fine.
5. **Nothing outside the criteria.** No extra walks "while here". New scope gets its own criteria.
6. **Under 2 minutes.** Each test has a hard 120 s limit; a test that can't fit is split, not given more time. Wait for the screen to be ready, not a fixed sleep.
7. **Visual changes** are compared item by item against the agreed mock-up, and `tools/screens/align.py` passes on the screens that ran.
8. **Release smoke check.** The released build installs, opens, plays and the changed screen works on a real TV device. Feature testing does not happen there.

## CI

Check (lint and build, plus the grep gates for colours, provider names and list redraws) runs on every ready PR. Emulator workflows start by hand. Merge when criteria are met, review is clean and CI is green.
