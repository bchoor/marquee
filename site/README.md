# marquee.icaruslab.dev

The landing page (`index.html`) and privacy policy (`privacy.html`, linked from the Play listing).

Served by the Cloudflare Worker `marquee-site` on the custom domain `marquee.icaruslab.dev`.
`worker.js` is built from these files: `python3 site/build.py` writes `site/dist/worker.js`, which inlines
both pages and the icon (`/icon.png`, `/icon.svg`, `/banner.png` from the brand assets in `site/`).
Upload it as the Worker's module script (Cloudflare dashboard, `wrangler deploy site/dist/worker.js`, or the API).
