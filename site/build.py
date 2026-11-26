"""Builds dist/worker.js: one Cloudflare Worker that serves the landing page, the privacy page and the icons."""
import base64, json, pathlib
here = pathlib.Path(__file__).parent
pages = {"/": "index.html", "/privacy": "privacy.html"}
files = {"/icon.png": ("icon.png", "image/png"), "/banner.png": ("banner.png", "image/png"), "/icon.svg": ("icon.svg", "image/svg+xml")}
html = {k: (here / v).read_text() for k, v in pages.items()}
bins = {k: [base64.b64encode((here / f).read_bytes()).decode(), t] for k, (f, t) in files.items()}
js = """const HTML = %s;
const BIN = %s;
const SEC = {"x-content-type-options": "nosniff", "referrer-policy": "strict-origin-when-cross-origin"};
export default {
  async fetch(req) {
    const path = new URL(req.url).pathname.replace(/\\/+$/, "") || "/";
    if (HTML[path]) return new Response(HTML[path], {headers: {...SEC, "content-type": "text/html; charset=utf-8", "cache-control": "public, max-age=300"}});
    if (BIN[path]) {
      const [b64, type] = BIN[path];
      const bytes = Uint8Array.from(atob(b64), c => c.charCodeAt(0));
      return new Response(bytes, {headers: {...SEC, "content-type": type, "cache-control": "public, max-age=86400"}});
    }
    return new Response("Not found", {status: 404, headers: SEC});
  }
};
""" % (json.dumps(html), json.dumps(bins))
(here / "dist").mkdir(exist_ok=True)
(here / "dist" / "worker.js").write_text(js)
print(len(js))
