# Search: keyboard and remote

The rule: **the TV's own keyboard (Gboard) owns the remote while it is up. Marquee never reads a key before the keyboard does.** The box is Android's own `SearchView` (text box, magnifier, clear X).

Android delivers a key to the keyboard first, then to the app (the frame's `dispatchKeyEvent` runs after the keyboard). So the keyboard is one more plane above the page (nav-spec.md planes), run by the system: no code opens, closes or steers it except the two standard calls below.

| Keyboard | Key | What happens | Who does it |
|---|---|---|---|
| Open | ▲ ▼ ◀ ▶ | Moves over the keyboard's keys | Gboard |
| Open | OK | Types the key | Gboard |
| Open | Search key | Keyboard closes, remote stays on the box (▼ to the results) | `hideSoftInputFromWindow` (the Fire TV keyboard sends Search on Back too) |
| Open | Back | Keyboard closes, remote stays on the field | `SearchView` takes Back first; its `clearFocus()` is overridden to only close the keyboard |
| Closed, on field | ▼ | First result (results zone) | Frame zones (`stack(line, results)`) |
| Closed, on field | ▶ | Clear (X, when there is text), then recent searches | Frame zones |
| Closed, on X | OK | Box empties, old results go, keyboard opens | Android `SearchView` |
| Closed, on field | OK | Keyboard opens | `showSoftInput(SHOW_FORCED)`, as Leanback's `SearchBar` does (TV keyboards ignore the implicit show) |
| Closed, on field | Back | Side menu (Discover pick: back to Discover) | Frame `back()`, from the same override (the keyboard was not up) |
| Closed, on a result | ▲ from top row | The field (keyboard stays closed) | Frame zones |

- Opening Search shows the keyboard (`stateVisible`). Coming back to Search with Back does not.
- Typing searches after 600 ms; the keyboard stays up until you close it. Nothing hides it by itself.
- Voice: the keyboard's own press-and-hold mic key. No separate mic button (Bikram approved dropping it, 2026-11-28). No IME flags that hide the mic key.
- Removed: `onKeyPreIme` override, the keyboard auto-hide, the "Back right after auto-hide" timer, and the hand-picked first-result focus.
- Kept: Home's rows, new query clears old results at once, best match first, Collections never lead, person rows (Starring / Supporting / Directed by / Appearances), recent searches.
- Stock look: SearchView exactly as Android draws it (no tint, no own box or focus ring). Bikram, 2026-11-28.
