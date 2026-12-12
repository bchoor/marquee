# Design: how the app's screens are built

This is the mental model behind every screen. Read it before adding anything a person sees.
For skins, also read `app/src/main/java/dev/icaruslab/marquee/marquee/skin/README.md`.

## The model: data, templates, skins

Every screen has three layers, and each one has a single job.

1. **Data.** What the source sends: a title, its sources, progress, people, ratings. It comes from
   add-ons, the server or extensions, and the app does not reshape it (see `AGENTS.md`).
2. **Templates.** One building block for each idea a person sees on screen: a play button, a progress
   bar, a source line, a film card. A template takes data and draws it. It also owns how it behaves:
   focus, what OK does, and what moves while the remote moves.
3. **Skins.** How the templates look: sizes, colours, fonts, which templates a page uses and where they
   go. A skin never draws an idea itself.

A page puts templates together. When two pages show the same idea, they use the same template, so
it looks and behaves the same wherever it appears.

## Rules

- **One template per idea.** There is one play button, one progress bar and one source line. Before
  you build something, look in the catalogue below. If the idea is already there, use that template.
- **A new idea starts as a template.** If nothing fits, add a template to the UI kit (`Ui.kt`,
  `Frame.kt`) or to `skin/`, add it to this catalogue, then use it. Never build a one-off inside a
  page.
- **Change the template, not the page.** When an idea needs to look or behave differently, change
  its template, and every page that uses it changes with it. Never fork a copy for one page.
- **Templates take data, not pages.** A template's inputs are plain values (words, a fraction, a
  list). It never reads a page's state, so any page can use it.
- **Skins choose; they don't build.** A skin picks templates, sizes and tokens. Colours are named
  tokens (`Ui.kt`, a skin's `Tokens.kt`).
- **One corner for pills.** Pills, chips, tabs, tokens and the tracks that group them all use
  `Ui.PILL_R` (a full capsule). A pill inside a track sits concentric with it because the track's
  padding is the same all round. Never type a corner radius for these.
- **Fast is built in.** Templates paint only what is already in memory, change only what changed, and
  keep their room reserved so nothing jumps (see "Fast by design" in the skin README). A page that
  uses templates is fast without extra work.

## Catalogue

| Idea | Template | Where it's used |
|---|---|---|
| Text | `label(...)`; `reserve = true` for text that changes as the remote moves | everywhere |
| Button with words | `pillButton` | title pages, dialogs |
| Round icon button | `IconPill`, `iconButton` | title page icon row |
| A line of a left-hand list, with its count | `skin/ListLine` (name + right-aligned `countChip`) | inside `Anchors` |
| A drawer's left anchors (a section each, with its count; the remote on one shows or jumps to it) | `skin/Anchors` | seasons and their blocks of 100, Sports leagues, Cast parts |
| Play or resume a title | `ResumeRow` (button, progress, time left, source it plays) | Modern title hero, Modern film card |
| Tag on a card | `badge(text, Badge.*)` | cards, sources, film cards |
| Facts line (year, length, IMDb, language) | `MetaLine` | heroes, film cards |
| Hero facts for the focused title | `HeroFacts` | browse heroes |
| Spotlight card: a title's name, facts, genre and language chips, story, Starring and Director | `skin/Spotlight` drawing `HeroFacts.Facts`, size `ROW` or `LIST` | Modern Search and person rows (`Cards` with `spotlight`), film cards in Similar titles and Collections (`TitleRows`) |
| Browse card | `Cards` with the skin's `CardLook` | browse rows |
| Ranked row (place number beside each poster) | `Cards` with `display = "ranked"` | rows whose catalog sets `display: ranked` (Modern) |
| Tile row (wide art, name on the art) | `Cards` with `display = "tiles"` | rows whose catalog sets `display: tiles` (Modern) |
| Episode or film rows | `TitleRows` (episode still, small poster, or film card) | title page lists, Modern drawer |
| Sources list and filter | the sources panel and `Sheet` | title pages |
| Tabs | `Tabs`, `PillRow` | title pages, browse pages |
| Lists and scrollers | `scrollList`, `hScroll`, `vScroll`, `PaneList`; lists change through `swapIn` | everywhere |
| Remote focus between areas | `Zone` and `Exit` (`Frame.kt`) | every page |
| Side menu | `SideMenu` | every page |

When you add a template, add its row here in the same PR.
