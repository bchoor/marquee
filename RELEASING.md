# Releasing Marquee

Releases are cut by hand, with notes, whenever a batch of work is ready for the TV.

## Version numbers

`vMAJOR.MINOR.PATCH`, kept in `version.txt`:
- **Patch** (`v0.1.1`, `v0.1.2`, …): the default for every release.
- **Minor** (`v0.2.0`): only when Bikram asks for a minor bump after significant changes.
- The Android version code is `30000 + MAJOR*10000 + MINOR*100 + PATCH`. It must only go up, or the TV refuses the update.

## Cutting a release

1. Merge the work to `main`.
2. On `main`, set `version.txt` to the new version.
3. Write `docs/releases/vX.Y.Z.md`, following the shape of the earlier notes.
4. Commit both, then tag and push: `git tag vX.Y.Z && git push origin main vX.Y.Z`.
5. The Build workflow checks that the tag matches `version.txt` and that the notes exist. It builds the signed APK and publishes the GitHub release, with the notes and `marquee-vX.Y.Z.apk` attached.

## Notes shape

```
## Shipped     new things you can see or use
## Changed     things that work differently now
## Fixed       bugs that are gone
```
Write for the person watching the TV, not for the code. Leave out an empty section.
