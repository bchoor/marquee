# Marquee: agent rules

- Native Android TV app over Stremio add-ons (see README.md). Builds run only in GitHub Actions (Build workflow). The signed APK is the run's `marquee` artifact.
- **Every batch of work that reaches the TV ships as a release with notes.** Follow RELEASING.md. Bump the patch by default; bump the minor only when Bikram asks.
- Keep the signing key and `applicationId` (`com.bchoor.marquee`) unchanged, and keep the version code rising, so updates install over the TV's copy.
- Code is derived from dx.bi (GPL-3.0): keep LICENSE and NOTICE.md, and credit dx.bi. Never use dx.bi's name or logo as branding.
- No unit tests. Verify on the TV.
