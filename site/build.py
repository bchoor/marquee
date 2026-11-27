"""Builds dist/worker.js: one Cloudflare Worker that serves the landing page, the privacy page and the icons."""
import base64, json, pathlib
here = pathlib.Path(__file__).parent
pages = {"/": "index.html", "/privacy": "privacy.html"}
files = {"/icon.svg": ("icon.svg", "image/svg+xml"), "/demo.m3u": ("demo.m3u", "audio/x-mpegurl")}
import re
def mini(t):
    t = re.sub(r"\n\s+", "\n", t)
    t = re.sub(r"/\*.*?\*/", "", t, flags=re.S)
    return t
STYLE = re.compile(r"<style>(.*?)</style>", re.S)
css = mini(STYLE.search((here / "index.html").read_text()).group(1))
html = {k: STYLE.sub('<link rel="stylesheet" href="/style.css">', mini((here / v).read_text())) for k, v in pages.items()}
bins = {k: [(here / f).read_text(), t] for k, (f, t) in files.items()}
bins["/style.css"] = [css, "text/css; charset=utf-8"]
js = """const HTML = %s;
const BIN = %s;
const SEC = {"x-content-type-options": "nosniff", "referrer-policy": "strict-origin-when-cross-origin"};
export default {
  async fetch(req) {
    const path = new URL(req.url).pathname.replace(/\\/+$/, "") || "/";
    if (HTML[path]) return new Response(HTML[path], {headers: {...SEC, "content-type": "text/html; charset=utf-8", "cache-control": "public, max-age=300"}});
    if (BIN[path]) {
      const [body, type] = BIN[path];
      return new Response(body, {headers: {...SEC, "content-type": type, "cache-control": "public, max-age=86400"}});
    }
    return new Response("Not found", {status: 404, headers: SEC});
  }
};
""" % (json.dumps(html), json.dumps(bins))
(here / "dist").mkdir(exist_ok=True)
(here / "dist" / "worker.js").write_text(js)
print(len(js))
