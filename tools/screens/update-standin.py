#!/usr/bin/env python3
"""A stand-in for the GitHub releases feed, for checking Settings > App > Updates on an emulator.

  update-standin.py APK_DIR

Serves APK_DIR on port 18765 with no caching. /latest.json offers what APK_DIR/mode says: current (v0.3.90),
new (v0.3.91) or bad (v0.3.91 with a wrong checksum). APK_DIR holds marquee-arm32/arm64-v0.3.90/0.3.91.apk, built
with MARQUEE_UPDATE_FEED=http://10.0.2.2:18765/latest.json and the same (test) key.
"""
import hashlib, http.server, json, os, sys
DIR = os.path.abspath(sys.argv[1])
PORT = 18765
def sha(p): return hashlib.sha256(open(p, "rb").read()).hexdigest()
def feed():
    mode = open(os.path.join(DIR, "mode")).read().strip() if os.path.exists(os.path.join(DIR, "mode")) else "current"
    v = "0.3.90" if mode == "current" else "0.3.91"
    assets = []
    for abi in ("arm32", "arm64"):
        n = f"marquee-{abi}-v{v}.apk"; p = os.path.join(DIR, n)
        d = sha(p) if mode != "bad" else "0" * 64
        assets.append({"name": n, "size": os.path.getsize(p), "digest": "sha256:" + d,
                       "browser_download_url": f"http://10.0.2.2:{PORT}/{n}"})
    return {"tag_name": "v" + v, "assets": assets}
class H(http.server.SimpleHTTPRequestHandler):
    def __init__(s, *a, **k): super().__init__(*a, directory=DIR, **k)
    def end_headers(s): s.send_header("Cache-Control", "no-store"); super().end_headers()
    def do_GET(s):
        if s.path.startswith("/latest.json"):
            b = json.dumps(feed()).encode(); s.send_response(200)
            s.send_header("Content-Type", "application/json"); s.send_header("Content-Length", str(len(b))); s.end_headers(); s.wfile.write(b)
        else: super().do_GET()
http.server.ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
