#!/usr/bin/env python3
"""Stand-in for tools/screens/mainthread.sh: a Stremio account with one add-on that answers with many sources.
usage: mainthread-standin.py PORT COUNT"""
import json, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT, COUNT = int(sys.argv[1]), int(sys.argv[2])
BASE = "http://10.0.2.2:%d" % PORT  # the host, as the emulator sees it
MANIFEST = {"id": "test.many", "version": "1.0.0", "name": "Many", "resources": ["stream"],
            "types": ["movie", "series"], "idPrefixes": ["tt"], "catalogs": []}
# The film the check opens: a title of several words, and file names that start with it
STREAMS = [{"name": "Many\n%s" % res, "url": "%s/file/%d.mkv" % (BASE, i),
            "title": "The.Shawshank.Redemption.1994.%s.WEB-DL.x264-GRP%d.mkv\n👤 %d 💾 %d GB\n🇬🇧 / 🇮🇹"
                     % (res, i, i % 90, 1 + i % 40)}
           for i, res in ((i, ("2160p", "1080p", "720p")[i % 3]) for i in range(COUNT))]


class Handler(BaseHTTPRequestHandler):
    def send(self, body, code=200):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/addon/manifest.json":
            return self.send(MANIFEST)
        if self.path.startswith("/addon/stream/"):
            return self.send({"streams": STREAMS})
        self.send({}, 404)

    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if self.path == "/api/addonCollectionGet":
            return self.send({"result": {"addons": [{"transportUrl": BASE + "/addon/manifest.json", "manifest": MANIFEST}]}})
        self.send({"result": [] if self.path == "/api/datastoreGet" else {}})

    def log_message(self, *args):
        pass


ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
