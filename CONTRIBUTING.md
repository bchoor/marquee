# Contributing to Marquee

Marquee is free software under the GPL-3.0-or-later. Fork it, change it, make it better. Contributions are welcome.

## Before you start

- For anything bigger than a small fix, open an [issue](https://github.com/bchoor/marquee/issues) first so we can agree on the idea.
- Small, focused pull requests are the easiest to review. One change per PR.
- By contributing, you agree your code is licensed GPL-3.0-or-later. Code copied from another project goes on the `REUSE.toml` list with its own licence and is credited in [NOTICE.md](NOTICE.md).

## Building

Builds run in GitHub Actions (the Build workflow); the signed APK is the run's `marquee` artifact. Every PR runs the Check workflow (lint and build).

## House rules

- **Keep it small.** The app is about 21,000 lines on purpose. Prefer deleting code to adding it.
- **The main thread only draws.** Fetching and parsing run off the main thread. A focus change only paints what is already in memory. Lists change through `swapIn(old, new, key)` in `Ui.kt`, never `notifyDataSetChanged()`. The Check workflow fails a change that breaks this.
- **UI building blocks live in `Ui.kt`.** Use them instead of raw views.
- **No unit tests.** Test by running the app in an emulator and walking the change; say what you tested in the PR.
- **Show what the source gives you.** The app does not patch names or data. Fix those at the source.

## Reporting bugs

Use the bug template. Include your device, Android or Fire OS version, the app version (Settings > About), and the steps to repeat it.

## Security

See [SECURITY.md](SECURITY.md).
