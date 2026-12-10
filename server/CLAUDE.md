# marquee-server: agent rules

- Self-hosted HTTP server the Marquee TV app talks to directly (not a Stremio add-on): scrub pictures, Jellyfin/Emby library, TMDB, and extensions (downloads included) by capability, never a provider by name. Build plan and API: the spec at `marquee/glue/spec.md` in the project files (it predates the rename).
- **No unit tests, ever.** Never write test files or harnesses. Verify live (run the binary, `curl` it, check the log) and say what was not verified. `go build ./... && go vet ./...` must pass.
- **Go stdlib first.** No web framework. SQLite (modernc.org/sqlite, pure Go, CGO off) is the one database, in <data>/marquee.db, for per-profile prefs (favorites, recents, settings). Older JSON files stay as they are. Add a dependency only when the stdlib cannot do the job, and say why in the PR.
- **GPL-3.0-or-later** for all our code (see the repository root LICENSE and NOTICE.md). Anything copied from another project must be listed in the root `NOTICE.md` and `REUSE.toml` and keep its licence.
- **Never log stream URLs.** Log the host only. This includes the `?url=` query of `/scrub` and any URL carrying a media-server key.
- **Keys and tokens are never committed.** Not in code, docs, examples or the Dockerfile; examples use placeholders. Secrets come from environment variables.
