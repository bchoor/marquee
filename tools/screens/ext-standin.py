#!/usr/bin/env python3
"""A stand-in extension for marquee-server (docs/extensions.md): an extension that lists one row for the main profile
(no X-Marquee-Profile header) and none for every other profile, as an extension with profile mapping does for a profile
with no pick. Usage: ext-standin.py PORT"""
import json, sys
from http.server import BaseHTTPRequestHandler, HTTPServer

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def send(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        p = self.path.split("?")[0]
        mapped = not self.headers.get("X-Marquee-Profile")
        if p == "/manifest": return self.send(200, {"id": "hulu", "name": "Hulu", "version": "1.0.0", "api": 1, "capabilities": ["catalog"]})
        if p == "/catalog/rows": return self.send(200, {"rows": [{"id": "shows", "title": "Hulu shows", "items": []}] if mapped else []})
        if p == "/catalog/rows/shows":
            return self.send(200, {"items": [{"id": "s1", "type": "series", "title": "Stand-in show"}], "total": 1, "offset": 0})
        return self.send(404, {"error": "no"})

HTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
