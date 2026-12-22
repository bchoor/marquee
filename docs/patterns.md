# Canonical patterns

How the app does common things. A change follows these. When it can't, the code says why in a comment
holding `why:` on the line or just above it, and `tools/pattern-guard.sh` (the Check workflow) lets it pass.
An exception is allowed; an unexplained one is not.

| # | Pattern | The canonical way | Checked by the guard |
|---|---|---|---|
| 1 | Sign-in renewal | On a 401, refresh the token once (one refresh shared by every waiting call), then retry. Sign out only when the refresh itself is refused. | no (review) |
| 2 | One load path per screen | A screen keeps one state and draws it in one place. Every source feeds that state, never the views. | no (review) |
| 3 | Cache first | Show the kept copy at once, then refresh in place. No blank screen, nothing jumps. | no (review) |
| 4 | One model per data | Library state (watched, progress, spot) is read through its model, never as raw JSON in a screen. | yes |
| 5 | Errors are never silent | A caught error is shown, logged with a reason, or carries a `why:` saying why nothing is needed. | yes |
| 6 | Order from events, not timers | Wait for the callback, listener or lifecycle state. A timer is for clocks, polls, debounces and time-outs, and says so. | yes |
| 7 | One state per flow | A flow with several steps is one sealed state, not a set of booleans. | yes (new flags) |
| 8 | Work follows the lifecycle | Work runs in a lifecycle or app scope that is cancelled when its owner goes. No raw threads or GlobalScope. | yes |
| 9 | Focus from the layout | Remote focus moves through the screen's row and column model. No focus grabbed a frame later, no per-view focus wiring. | yes |
| 10 | Skins own the look | A screen asks its skin. It never branches on which skin is on. | yes |
| 11 | No provider branches | Code sees capabilities, never a provider by name. | own Check step |
| 12 | Sync writes merge | Read the server copy, merge, then write. Never overwrite another device's change. | no (review) |
| 13 | Change only what changed | Lists change through `swapIn`; view groups are not emptied and rebuilt. | yes |
| 14 | No test hooks in the shipped app | Checks drive the real app against stand-in servers. Debug-only aids live in the debug source set. | yes |
| 15 | Logs carry a reason and a host | Never a URL, URI, link or token. | yes |

Run the guard locally: `tools/pattern-guard.sh` (compares your branch with `origin/main`).
