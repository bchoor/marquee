# Releasing Marquee

Releases are cut by hand, with notes, whenever a batch of work is ready for the TV.

## Version numbers

`vMAJOR.MINOR.PATCH`, kept in `version.txt`:
- **Patch** (`v0.1.1`, `v0.1.2`, …): the default for every release.
- **Minor** (`v0.2.0`): only when Bikram asks for a minor bump after significant changes.
- The Android version code is `30000 + MAJOR*1000000 + MINOR*10000 + PATCH` from 0.1.100 (0.1.100 = 40100, 0.2.0 = 50000). Up to 0.1.99 it was `30000 + MAJOR*10000 + MINOR*100 + PATCH`. It must only go up, or the TV refuses the update.

## Cutting a release

1. Merge the work to `main`.
2. Run the **Release** workflow on `main` (Actions, Run workflow) with the new `version` (e.g. `0.2.88`) and the release notes in `notes`, or leave `notes` empty if `docs/releases/vX.Y.Z.md` is already on `main`. From the CLI: `gh workflow run release.yml -f version=0.2.88 -f notes="$(cat notes.md)"`.
3. That one run opens a bot PR with `version.txt` and `docs/releases/vX.Y.Z.md` and merges it at once (`main` only takes PRs), builds the two signed APKs, tags the commit `vX.Y.Z` and publishes the GitHub release with the notes and both attached: `marquee-arm32-vX.Y.Z.apk` (32-bit ARM: the Bravia, the Fire TV Cube and most TVs) and `marquee-arm64-vX.Y.Z.apk` (64-bit ARM). It refuses a version that isn't higher than `version.txt` or is already released. The PR is made with the workflow token, so no second run starts. Merging a bump by hand builds nothing. Needs the repo setting "Allow GitHub Actions to create and approve pull requests". Don't push a tag.
4. If the build fails after the commit, run the Build workflow on `main` with **release** ticked to re-try the cut.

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
