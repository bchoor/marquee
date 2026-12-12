# Skins

A skin is how Marquee looks. Every skin shows the same data. The user picks one in Settings, and each page keeps
the skin it opened with until it is closed.

| Skin | Folder | What it is |
|---|---|---|
| Classic | `classic/` | Marquee's first look: a hero over rows of posters, and the title page with its sources beside the episodes. |

Search is always drawn in Classic for now (Bikram, 2026-12-12). The player and the profile picker are not part of
any skin.

## The interface (`Skin.kt`)

| Part | What the skin returns | Where the app uses it |
|---|---|---|
| `hero(act, tmdbScore)` | a `HeroPart`: the focused title's art (`art`), its words (`view`), `show(item)` and `clear(hint)` | Home, Discover, Search |
| `cards(items, wide, onFocus, onOpen, compact, below, resume)` | a `CardRow`: one row's cards, changed with `set(list)` | every row of a browse page (`RowsAdapter`) |
| `rowHeading(ctx)` | the text view for a row's name | `RowsAdapter` |
| `browse(act, line, hero, body, second)` | the whole page: hero, page line, rows | Home, Discover, Search |
| `titlePage` | the activity a title opens on | `Session.open`, a title's own links |

What stays in the app, shared by every skin:

- **Reading data.** Add-on catalogs, details, TMDB, Trakt, the server and extensions are read and parsed off the main
  thread (`Api.read`, `offMain`). A skin gets finished `Item`s and rows, and reads a title's details only through
  the app's cached calls (`Session.meta`, `Tmdb.language`), never on the main thread.
- **How rows move.** `RowsAdapter` and `rowsList` (Session.kt) keep each row's place, dock the focused row at the
  top and change rows through `swapIn`. A skin only builds the cards and the row's heading.
- **Keys and focus.** `PageActivity` (Frame.kt): the side menu, zones, Back, Hold OK.

## Rules for a skin

- One folder, `skin/<key>/`, holds all of a skin's parts. Nothing outside it knows a skin's classes: the app talks
  only to `Skin`. Add the skin to `Skins.all`.
- A skin's `key` is stored in settings: never change it once released.
- Colours are named tokens: in `Ui.kt`, or in the skin's own `Tokens.kt` (the Check workflow allows both).
- Smooth lists (CLAUDE.md): a card redraws only when its item changed (`swapIn`), and a focus change only paints
  what is already in memory. `MainWatch` and `tools/screens/smooth.sh` check it.
- Every line of the hero keeps its height (`label(..., reserve = true)`), so the rows under it never jump.
- Use the UI kit (`Ui.kt`: `label`, `pillButton`, `iconButton`, `badge`, `focusCard`, `scrollList`), never raw
  scrollers.

## Adding a skin

1. Make `skin/<key>/` with an `object <Name>Skin : Skin`.
2. Build its parts, starting from Classic's files as an example.
3. Add it to `Skins.all`.
