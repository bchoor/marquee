# marquee.icaruslab.dev

The landing page (`index.html`), privacy policy (`privacy.html`, linked from the Play listing as `/privacy`), terms of use (`terms.html`, `/terms`) and the demo playlist (`demo.m3u`).

Served by the Cloudflare Worker `marquee-site` as static assets: no build step, every file here is served as is.
Deploy from this folder with `npx wrangler deploy` (config in `wrangler.jsonc`, headers in `_headers`).

- `media/`: the README clips as short MP4 loops with a still (`.jpg`), made from `docs/screens/` with ffmpeg
  (`-c:v libx264 -crf 28 -an -movflags +faststart`, at most 1280 wide). Open films only (Blender Foundation, CC BY).
- `fonts/`: Space Grotesk and Inter, Latin subset, self-hosted so the pages call no other site (SIL OFL 1.1).
- Motion lives only in the hero: a pinned TV flips three clips as you scroll. Everything below is a plain page.
