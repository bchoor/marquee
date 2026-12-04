# Marquee: agent rules

- This repo holds two parts: the Android TV app (root: `app/`, `native/`, `tools/`) and marquee-server (`server/`, Go, its own rules in `server/CLAUDE.md`). App releases use `v*` tags and the Build workflow; the server image uses `server-v*` tags and the server workflow.

- Native Android TV app over Stremio add-ons (see README.md). Builds run only in GitHub Actions (Build workflow). The signed APK is the run's `marquee` artifact.
- **Every batch of work that reaches the TV ships as a release with notes.** Follow RELEASING.md. Bump the patch by default; bump the minor only when Bikram asks.
- Keep the signing key and `applicationId` (`com.bchoor.marquee`) unchanged, and keep the version code rising, so updates install over the TV's copy.
- Code is derived from dx.bi (GPL-3.0): keep LICENSE and NOTICE.md, and credit dx.bi. Never use dx.bi's name or logo as branding.
- Licences: our own code (app and `server/`) is GPL-3.0-or-later; the player files that came from dx.bi are GPL-3.0-or-later with dx.bi's copyright and are listed in REUSE.toml. A new file is ours (GPL-3.0-or-later). Anything copied from dx.bi or another project goes on that list with its own licence. The app and server ship under GPL-3.0-or-later.
- No unit tests. Test in the emulator as REVIEW.md says (every test under 2 minutes); the Cube is only the release smoke check.
- UI building blocks live in `marquee/Ui.kt`; use them, never raw views (Bikram: "managed centrally"):
  - Scrollers: `hScroll` / `vScroll` / `scrollList` only. They clip at their own edge, so a focused card grows whole and nothing spills behind another panel. Never set `clipChildren`/`clipToPadding` on them.
  - Text that changes as the remote moves (plots, hero titles, details) uses `label(..., reserve = true)`, so it keeps its height and nothing under it jumps.
- **Smooth lists** (Bikram, 2026-11-29: the main thread only draws). The Check workflow (lint + build, on every PR) fails a change that breaks the first two:
  - **A card redraws only when what it shows changed.** Every list changes through `swapIn(old, new, key)` in `Ui.kt`. Its items are data classes holding everything the card shows (`Row`, `Item`, `TitleRow`, `FilmRow`, `SourcesAdapter.Card`), so an equal item is left alone. A list of rows keeps each row's own card adapter and swaps its cards too (`CardsAdapter.set`). Never `notifyDataSetChanged()` or a whole-range change.
  - **Fetching and parsing run off the main thread, inside the module.** An add-on call is `Api.read(url) { json -> parse }` (never `Api.get`), and a module's suspend function that turns answers into cards (TMDB, Collections) runs in `offMain { }`. Pages get finished results and only put them on screen.
  - **Nothing slow on a focus change.** A focus listener only paints what is already in memory; anything it needs from the network or a parse is launched, and drawn when it arrives.
  - Check: `MainWatch` (debug builds) logs every main-thread message over 16 ms with the `traced()` sections inside it; `tools/screens/smooth.sh` reads it on Home, a show and a collection.
