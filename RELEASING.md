# Releasing Marquee

Releases are cut by hand, with notes, whenever a batch of work is ready for the TV.

## Version numbers

`vMAJOR.MINOR.PATCH`, kept in `version.txt`:
- **Patch** (`v0.1.1`, `v0.1.2`, …): the default for every release.
- **Minor** (`v0.2.0`): only when Bikram asks for a minor bump after significant changes.
- The Android version code is `30000 + MAJOR*1000000 + MINOR*10000 + PATCH` from 0.1.100 (0.1.100 = 40100, 0.2.0 = 50000). Up to 0.1.99 it was `30000 + MAJOR*10000 + MINOR*100 + PATCH`. It must only go up, or the TV refuses the update.

## Cutting a release

1. Merge the work to `main`.
2. On `main`, set `version.txt` to the new version.
3. Write `docs/releases/vX.Y.Z.md`, following the shape of the earlier notes.
4. Merge both to `main` in one commit (the release PR). That is the cut: a push to `main` that changes `version.txt` starts exactly one Build run, which tags that commit `v<version.txt>` itself and refuses a version that's already released. Other merges start no build (Bikram, 2026-12-03). Don't push a tag, and don't run the Build workflow by hand as well; run it on `main` with **release** ticked only to re-try a cut whose build failed.
5. The Build workflow checks that the tag matches `version.txt` and that the notes exist. It builds two signed APKs, one per processor, and publishes the GitHub release with the notes and both attached: `marquee-arm32-vX.Y.Z.apk` (32-bit ARM: the Bravia, the Fire TV Cube and most TVs) and `marquee-arm64-vX.Y.Z.apk` (64-bit ARM).

## Notes shape

Notes follow bchoor/hub's style:

```
One line on what this release is.

## Key takeaways
- [Feature] / [Fix] / [Performance] one line each, most important first

## Details
### <area>   (Home and Search, Title page and sources, Player, Look, …)
- what changed, written for the person watching the TV
```
