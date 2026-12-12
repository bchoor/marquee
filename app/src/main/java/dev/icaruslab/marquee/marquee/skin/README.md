# Skins

The model behind skins and templates is in `docs/design.md`.

A skin is how Marquee looks. Every skin shows the same data. The user picks one in Settings → Home → Skin, and each
page keeps the skin it opened with until it is closed (Home is drawn again on its return from Settings). Settings keeps
the skin's place in `Skins.all`, so new skins only ever go at the end.

| Skin | Folder | What it is |
|---|---|---|
| Classic | `classic/` | Marquee's first look: a hero over rows of posters, and the title page with its sources beside the episodes. |
| Modern | `modern/` | The lean-back look (code name Matinee): large art across the right, bigger rounder cards, the name under every poster and its year and score on the focused one, the title's logo on a Continue watching picture, the language spelled out. Title pages: hero, Play, tabs and a drawer, moved by its rows and columns. |

Search follows the skin: Classic keeps Android's search box and the TV's keyboard; a skin whose `search` is a
`SearchLook(matinee = true)` (Modern) gets the app's own letter keyboard (`LetterKeys`), suggestions, and tabs (All,
Movies, Shows, Collections) on the page line. The player and the profile picker are not part of any skin.

## The interface (`Skin.kt`)

| Part | What the skin returns | Where the app uses it |
|---|---|---|
| `hero(act, tmdbScore)` | a `HeroPart`: the focused title's art (`art`), its words (`view`), `show(item)` and `clear(hint)` | Home, Discover, Search |
| `cards(items, wide, onFocus, onOpen, compact, below, resume)` | a `CardRow`: one row's cards, changed with `set(list)` | every row of a browse page (`RowsAdapter`) |
| `rowHeading(ctx)` | the text view for a row's name | `RowsAdapter` |
| `browse(act, line, hero, body, second)` | the whole page: hero, page line, rows | Home, Discover, Search |
| `titlePage` | the activity a title opens on | `Session.open`, a title's own links |
| `search` | a `SearchLook`: `matinee` for the Modern Search page (letter keyboard, suggestions, tabs) | `SearchActivity` |
| `sportsDrawer` | whether Sports is the episodes layout (tabs Live, Upcoming, Previously aired; sports on the left, game cards, sources sliding in) instead of Home's two panels | Menu > Sports (`SportsActivity`) |
| `title` | a `TitleLook`: the title page's sizes and type, and `matinee` for the Modern page (hero, Resume, Your episode, bottom tabs, drawer) | `TitleActivity` |

What the skins share (in `skin/`, outside any skin's folder):

- `HeroFacts`: what a hero shows for the focused title (name, logo, art, meta line, genres, language, plot, people),
  read once and painted by each skin's hero.
- `LetterKeys`: the app's own letter keyboard for the remote (a to z, 0 to 9, space, delete, clear).
- `skinTab`: one tab of the Modern tab bar (a title page's tabs, Search's tabs).
- `Cards`: a row's cards and everything they do (keys, placeholders, Live TV channels, Sports, thumbs), drawn in the
  skin's `CardLook` (sizes, corner, name under posters, details on focus, logo on Continue watching).

What stays in the app, shared by every skin:

- **Reading data.** Add-on catalogs, details, TMDB, Trakt, the server and extensions are read and parsed off the main
  thread (`Api.read`, `offMain`). A skin gets finished `Item`s and rows, and reads a title's details only through
  the app's cached calls (`Session.meta`, `Tmdb.language`), never on the main thread.
- **How rows move.** `RowsAdapter` and `rowsList` (Session.kt) keep each row's place, dock the focused row at the
  top and change rows through `swapIn`. A skin only builds the cards and the row's heading.
- **Keys and focus.** `PageActivity` (Frame.kt): the side menu, zones, Back, Hold OK.

## Rows and columns

A skin's title page (`TitleLook.rows`) is a table: rows top to bottom, each a list of `TitlePart`s left to right
(buttons, Play, tabs, seasons, list, sources). The remote moves by that table alone (`PageActivity.grid` in Frame.kt),
the same way on every page and in every skin; no move is wired for one button.

- ◀ ▶ step inside a part, then to the next part showing in the row. Past the row's ends: nothing (◀ at the far left
  opens the menu; the sources' ▶ opens their filter sheet).
- ▲ ▼ step inside a part (a list), then to the row above or below: the part the remote was last in, else the row's
  list, else its first part showing. A row with nothing showing is passed over.
- What a part does is the app's: the tab row opens the drawer on its tab as the remote comes in and closes it as the
  remote leaves upward; the sources slide in and out; a season shows as the remote reaches it.
- Passing over an episode only browses it (its sources show). Resume changes only on OK.

Modern's table:

```
[ buttons ]
[ Play ]
[ tabs ]
[ seasons | list | sources ]
```

## Rules for a skin

- One folder, `skin/<key>/`, holds all of a skin's parts. Nothing outside it knows a skin's classes: the app talks
  only to `Skin`. Add the skin to `Skins.all`.
- A skin's `key` is stored in settings: never change it once released.
- Colours are named tokens: in `Ui.kt`, or in the skin's own `Tokens.kt` (the Check workflow allows both).
- Smooth lists (AGENTS.md): a card redraws only when its item changed (`swapIn`), and a focus change only paints
  what is already in memory. `MainWatch` and `tools/screens/smooth.sh` check it.
- Every line of the hero keeps its height (`label(..., reserve = true)`), so the rows under it never jump.
- Use the UI kit (`Ui.kt`: `label`, `pillButton`, `iconButton`, `badge`, `focusCard`, `scrollList`), never raw
  scrollers.

## Fast by design

A skin describes how things look; it never fetches, parses or loops over data. Everything slow-prone is the app's:
data arrives finished, rows change through `swapIn`, slides and fades run on a GPU layer (`withLayer`) on views
that stay drawn. Every affordance (sources, filters, seasons, tabs, Hold OK) is the app's, so a new skin only picks
a layout and a look for them. Check a new skin with `tools/screens/smooth.sh`: no main-thread message over 16 ms.

## Adding a skin

1. Make `skin/<key>/` with an `object <Name>Skin : Skin`.
2. Build its parts, starting from Classic's or Modern's files as an example; give `Cards` your `CardLook`.
3. Add it to the end of `Skins.all`. Settings lists it.
