# Diagnostics drop box

A Worker that takes the reports the app sends (`LogReport.kt`) and keeps each for 7 days.

- One route: `POST /v1/report`, header `X-Report-Kind` (`player`, `thumbnails`, `crash`, `error` or `manual`), at most 256 KB.
  `X-Report-Model` and `X-Report-Version` label the report. Everything else answers 404.
- Write only: nothing here reads or lists reports.
- Limits: 6 a minute per caller, 60 a minute in all, counted by one Durable Object.
- Read them with the account that owns the KV namespace: list the keys (each carries time, kind, model and
  version), then get one.
