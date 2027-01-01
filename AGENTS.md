# Agents guide

How any coding agent (or person) works in this repository. For the server, also read `server/CLAUDE.md`.

## What this is

- **Marquee**: a native Android TV app that plays titles from the user's own add-ons, plus **marquee-server** (`server/`, Go), a small self-hosted companion.
- Layout: `app/` and `native/` (the app), `server/` (Go), `tools/` (release, check and emulator scripts), `site/` (website), `docs/`.
- Licence: GPL-3.0-or-later. Anything copied from another project goes in `REUSE.toml` with its own licence and is credited in `NOTICE.md`.

## The one rule: generalize

- **Fix the mechanism, never the instance.** If one file, title, add-on, device or provider misbehaves, find what is wrong in the general code and fix that. Example: when a video container fails to parse, make the parser follow the format's own index for every file. Do not patch for that file.
- **No exception rules.** No `if (name == ...)`, no per-title, per-file, per-device or per-provider branches, no allow-lists or deny-lists of special cases. If a special case looks unavoidable, the design is wrong: step back and change the design.
- **Code sees add-ons and extensions generically.** The app and server know capabilities (play, download, catalog), never a provider by name. The Check workflow rejects provider names anywhere in the repository.
- **The app shows what the source sends.** No data wrangling, label patches or name clean-up in the app. Fix names and data at the source (the add-on, the server or the extension).
- **Prove the cause first.** Before changing code, trace the cause to a file and line. For a screen problem, reproduce it on an emulator first. Do not edit on a guess.

## Working rules

- **Keep it small.** Prefer deleting code to adding it. The app and the server stay lean. No new dependency unless the standard library cannot do the job; say why in the PR.
- **The main thread only draws and animates.** All other work runs off it, per-item work included (`tools/screens/mainthread.sh` fails a change that stalls it).
  - Fetching and parsing run off the main thread: `Api.read(url) { json -> parse }`, never `Api.get`; a suspend function that turns answers into cards runs in `offMain { }`.
  - A focus change paints only what is already in memory; anything slower is launched and drawn when it arrives.
  - Lists change through `swapIn(old, new, key)` in `Ui.kt`, never `notifyDataSetChanged()`. Items are data classes holding everything the card shows, so an equal item is left alone.
  - Smoothness is measured, not assumed: debug builds log slow frames (`MainWatch`), and `tools/screens/smooth.sh` reads them.
- **UI is modular.**
  - Read `docs/design.md` first: one template per idea (play button, progress, source line, card), reused on every page. A new idea becomes a template before any page uses it.
  - Building blocks live in `Ui.kt` (`label`, `hScroll`, `vScroll`, `scrollList`, `pillButton`, ...). Use them, never raw views or raw scrollers.
  - Text that changes as the remote moves uses `label(..., reserve = true)` so nothing under it jumps.
  - How browse pages and title pages look is a **skin**: one folder per skin under `marquee/skin/`, behind the `Skin` interface. Read `marquee/skin/README.md` before touching a hero, a card or a browse layout. Shared parts go in the UI kit or `skin/`, never copied between skins.
  - Colours are named tokens in `Ui.kt` or a skin's `Tokens.kt`, never typed inline.
- **No unit tests.** Do not add test files or harnesses. Verify on the running thing with the `verify` skill (`.claude/skills/verify/SKILL.md`) and say what you did not verify (see `REVIEW.md`).
- **Secrets never enter the repository** and are never logged. Stream URLs are never logged (host only). Examples use placeholders.

## Build and check

| What | Command |
|---|---|
| App: lint and debug APK (what CI runs) | `./gradlew lintFullDebug assembleFullDebug` |
| Server: build and vet | `cd server && go build ./... && go vet ./...` |
| Public-text check | `tools/text-guard.sh FILE...` |
| Pattern check (new exceptions need a `why:`) | `tools/pattern-guard.sh` (rules: `docs/patterns.md`) |
| Smoothness on Home, a show and a collection | `tools/screens/smooth.sh` (emulator) |
| Criteria tests on an emulator | `tools/screens/capture.sh tools/screens/tests/<test>.txt` |

- The Check workflow runs on every ready PR: lint, build, tokens-only colours, no provider names, no full-list redraws. The server workflow vets and builds `server/`.
- Test against **stand-in servers** (`tools/screens/*-standin.py`, `tools/playback/standin.py`), never a real user's account. One exception: the `verify` skill may reproduce a complaint on a throwaway copy of the signed-in Stremio emulator, looking only (no play, rating, list edit or sign out). Never a Nuvio profile.
- Releases: follow `RELEASING.md`. Bump the patch by default. Keep the signing key and application id unchanged and the version code rising so updates install over the old copy.

## Pull requests

- One change per PR, small and focused. Open an issue first for anything big.
- Start from a numbered list of requirements, each with one pass or fail check. The PR shows each check's before (fails without the change) and after (passes with it).
- Text is public and neutral: no private addresses, host names, e-mails, keys, provider or service names, no assistant, requester or attribution lines or footers, no session links. `tools/text-guard.sh` is the rule.
- Add one label: `bug`, `enhancement`, `documentation`, `release`, `server` or `chore`.
- Merge when the checks pass, review is clean and CI is green.
