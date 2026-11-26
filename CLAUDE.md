# Marquee: agent rules

- Native Android TV app over Stremio add-ons (see README.md). Builds run only in GitHub Actions (Build workflow). The signed APK is the run's `marquee` artifact.
- **Every batch of work that reaches the TV ships as a release with notes.** Follow RELEASING.md. Bump the patch by default; bump the minor only when Bikram asks.
- Keep the signing key and `applicationId` (`com.bchoor.marquee`) unchanged, and keep the version code rising, so updates install over the TV's copy.
- Code is derived from dx.bi (GPL-3.0): keep LICENSE and NOTICE.md, and credit dx.bi. Never use dx.bi's name or logo as branding.
- Licences: our own code is Apache-2.0; the player files that came from dx.bi stay GPL-3.0-or-later and are listed in REUSE.toml. A new file is ours (Apache-2.0). Anything copied from dx.bi or another GPL project goes on that list. The app as a whole ships under GPL-3.0.
- Only Bikram merges pull requests. Agents open PRs and never merge them, even small or docs-only ones (Bikram, 2026-11-26).
- No unit tests. Verify on the TV.
