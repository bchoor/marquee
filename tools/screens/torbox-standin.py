#!/usr/bin/env python3
# Stand-in TorBox for tests: GET /v1/api/torrents/mylist lists the torrents set with
# GET /set?hash=<40 hex>&p=<0-100>. p=100 marks it downloaded. Also serves
# GET /resolve/<anything>/<hash>/... like Torrentio: 302 to the film (argv[2]) once ready, else 404.
import json, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs
T = {}
FILM = sys.argv[2] if len(sys.argv) > 2 else "http://10.0.2.2:8096/film.mp4"
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): sys.stderr.write("standin: %s\n" % self.path.split("?")[0][:60])
    def send(self, code, body, ctype="application/json"):
        b = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        if u.path == "/set":
            h = q["hash"][0].lower(); p = float(q.get("p", ["0"])[0])
            T[h] = p; return self.send(200, {"ok": True, h: p})
        if u.path == "/v1/api/torrents/mylist":
            size = 4_000_000_000
            data = [{"hash": h, "download_state": "cached" if p >= 100 else "downloading", "progress": p / 100,
                     "download_speed": 0 if p >= 100 else 18_000_000, "size": size, "eta": 0 if p >= 100 else int((100 - p) * 30),
                     "seeds": 12, "download_present": p >= 100, "download_finished": p >= 100} for h, p in T.items()]
            return self.send(200, {"success": True, "data": data})
        if u.path.startswith("/resolve/"):
            h = next((s.lower() for s in u.path.split("/") if len(s) == 40), "")
            T.setdefault(h, 0.0)
            if T[h] >= 100:
                self.send_response(302); self.send_header("Location", FILM); self.send_header("Content-Length", "0"); self.end_headers(); return
            return self.send(404, b"downloading", "text/plain")
        self.send(404, {"error": "not found"})
ThreadingHTTPServer(("0.0.0.0", int(sys.argv[1]) if len(sys.argv) > 1 else 8790), H).serve_forever()
