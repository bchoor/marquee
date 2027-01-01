# Releasing Marquee

Releases are cut by hand, with notes, whenever a batch of work is ready for the TV.

## Version numbers

`vMAJOR.MINOR.PATCH`, kept in `version.txt`:
- **Patch** (`v0.1.1`, `v0.1.2`, …): the default for every release.
- **Minor** (`v0.2.0`): only when the maintainer asks for a minor bump after significant changes.
- The Android version code is `30000 + MAJOR*1000000 + MINOR*10000 + PATCH` from 0.1.100 (0.1.100 = 40100, 0.2.0 = 50000). Up to 0.1.99 it was `30000 + MAJOR*10000 + MINOR*100 + PATCH`. It must only go up, or the TV refuses the update.

## Cutting a release

1. Merge the work to `main`.
2. Write the notes (see below) to a file and run `tools/release.sh 0.2.88 notes.md` on the build host or laptop (gh signed in). Actions never opens or merges PRs.
3. The script opens the release PR (`version.txt` and `docs/releases/vX.Y.Z.md`), waits for Check, merges it, then runs the Build workflow on `main` with **release** ticked. That build tags the commit `vX.Y.Z` and publishes the GitHub release with the notes and both signed APKs attached: `marquee-arm32-vX.Y.Z.apk` (32-bit ARM: most TVs) and `marquee-arm64-vX.Y.Z.apk` (64-bit ARM). It refuses a version that isn't higher than `version.txt` or is already released. Don't push a tag.
4. If the build fails after the merge, run the Build workflow on `main` with **release** ticked to re-try the cut.

## Beta and public releases

Two update channels, set per TV in Settings > App > Update channel:
- **Stable** (default) follows public releases only. These are what people download from GitHub.
- **Beta** also follows pre-releases, so a maintainer's own TVs get every build without adding to the public download counts.

Every release is a beta by default: `tools/release.sh 0.2.88 notes.md` (or **release** in the Build workflow). Add `PUBLIC=1` (or tick **public**) to publish for everyone straight away. When a beta has proved itself, make it public with the same signed files, no rebuild:

```
gh release edit v0.2.88 --prerelease=false --latest
```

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
