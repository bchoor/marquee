#!/usr/bin/env python3
"""A stand-in Stremio account for recording a real live game (README live-sources.gif; the maintainer, 2026-12-09: "a very generic
game that nobody's gonna really like worry too much about"). The account's only add-on is a live sports add-on running on
the LAN, reached through this server, so the app lists and plays real games with no sign-in anywhere. Addresses are given
on the command line and are never written to a file or a log here.
Each game's first source is played through this server (/hls?u=...: playlists rewritten so every request comes back here),
so a stall can be made on cue: while the file STALL_FILE holds a time (epoch seconds) in the future, that source's
segment requests wait until then. The second source goes through here too: while HOLD_FILE holds a time in the future it
answers 503, so the app's check of it finds it only later (with debug.marquee.probebad set short); HOLD_FILE.1 does the
same for the first source (once the app has left it). The picture itself is
passed through untouched.
Usage: live-game-account.py PORT ADDON_MANIFEST_URL STALL_FILE HOLD_FILE"""
import base64, json, os, sys, time, urllib.request
from urllib.parse import urljoin, urlparse, parse_qs, quote
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT, ADDON, STALL, HOLD = int(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
ROOT = ADDON.rsplit("/", 1)[0]
BASE = "http://10.0.2.2:%d" % PORT
enc = lambda u: base64.urlsafe_b64encode(u.encode()).decode()
dec = lambda s: base64.urlsafe_b64decode(s.encode()).decode()
via = lambda u, n=1: BASE + "/hls?n=%d&u=" % n + quote(enc(u))

def fetch(url, timeout=20):
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"}), timeout=timeout) as r:
        return r.read(), r.headers.get("Content-Type", "application/octet-stream"), r.geturl()

def until(path):
    try: return float(open(path).read().strip())
    except Exception: return 0

def rewrite(text, base, n):
    out = []
    for line in text.splitlines():
        s = line.strip()
        if s and not s.startswith("#"): out.append(via(urljoin(base, s), n))
        elif 'URI="' in s:
            a, b = s.split('URI="', 1); u, c = b.split('"', 1); out.append('%sURI="%s"%s' % (a, via(urljoin(base, u), n), c))
        else: out.append(line)
    return "\n".join(out) + "\n"

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def raw(self, code, body, ctype):
        self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(body)))
        self.end_headers(); self.wfile.write(body)
    def send(self, code, obj): self.raw(code, json.dumps(obj).encode(), "application/json")
    def do_POST(self):
        p = self.path.split("?")[0]
        if p == "/api/addonCollectionGet":
            m = json.loads(fetch(ADDON)[0])
            return self.send(200, {"result": {"addons": [{"transportUrl": BASE + "/addon/manifest.json", "manifest": m}]}})
        if p == "/api/datastoreGet": return self.send(200, {"result": []})
        return self.send(200, {"result": {}})
    def do_GET(self):
        try:
            if self.path.startswith("/addon/"):
                body, ctype, _ = fetch(ROOT + self.path[len("/addon"):])
                if "/stream/" in self.path:
                    j = json.loads(body); n = 0
                    for s in j.get("streams", []):
                        if s.get("url") and n < 2: n += 1; s["url"] = via(s["url"], n)
                    body = json.dumps(j).encode()
                return self.raw(200, body, ctype)
            if self.path.startswith("/hls?"):
                q = parse_qs(urlparse(self.path).query); n = int(q.get("n", ["1"])[0]); url = dec(q["u"][0])
                if until(HOLD if n == 2 else HOLD + ".1") > time.time(): return self.send(503, {"message": "busy"})
                body, ctype, final = fetch(url)
                if body[:7] == b"#EXTM3U":
                    return self.raw(200, rewrite(body.decode("utf-8", "replace"), final, n).encode(), "application/vnd.apple.mpegurl")
                t = until(STALL) if n == 1 else 0
                if t > time.time(): time.sleep(t - time.time())
                return self.raw(200, body, ctype)
            return self.send(404, {"message": "not found"})
        except Exception as e:
            return self.send(502, {"message": type(e).__name__})

ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
