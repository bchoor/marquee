# Releasing Marquee

Releases are cut by hand, one per change that reaches `main`.

## Versions

- Tags are `vMAJOR.MINOR.PATCH`. The first release is `v0.1.0`.
- Every release is a patch bump (`v0.1.1`, `v0.1.2`, …) unless the owner asks for a minor bump.
- The app's version comes from the tag: `versionName` is the tag without the `v`, and `versionCode` is `30000 + MAJOR*10000 + MINOR*100 + PATCH`.

## Cutting a release

1. Make sure `main` holds everything going out.
2. Write the notes in the format below.
3. `gh release create vX.Y.Z --target main --title vX.Y.Z --notes-file notes.md`
4. Publishing starts the Build workflow, which builds the signed APK and attaches it to the release as `marquee.apk`. Check that the asset is there.

## Notes format

```
## Key takeaways

- [Feature] **Short title**: what changed, in one sentence, from the viewer's side.
- [Fix] **Short title**: what was wrong and what happens now.
- [Performance] **Short title**: …

## Details

Grouped by area (Player, Sources, Search, Title page, …), one bullet per change.
```
