#!/usr/bin/env python3
"""Stand-in Stremio API with one add-on: SerioussportSync (manifest id community.serioussportsync), for
tools/screens/tests/sports.sh. Its catalogs carry SerioussportSync's own ids and shape (catalog metas: id, type
movie, name, poster, posterShape, background, releaseInfo = the event's date). Fixed events, plus one dated 10 days
from today in ufc-recent (must never show: past only) and an upcoming and a qualifying catalog (never shown).
Usage: sports-standin.py PORT LOGFILE"""
import datetime, json, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

PORT = int(sys.argv[1]); LOG = open(sys.argv[2], "a")
BASE = "http://10.0.2.2:%d" % PORT
FUTURE = (datetime.date.today() + datetime.timedelta(days=10)).isoformat()

EVENTS = {
    "ufc-recent": [("UFC 334", "2026-11-29"), ("UFC Fight Night 294", "2026-11-22"), ("UFC Future Card", FUTURE),
                   ("UFC 322", "2025-11-15"), ("UFC 313", "2025-03-08")],
    "ufc-upcoming": [("UFC 335", FUTURE)],
    "f1-race": [("Qatar Grand Prix", "2026-11-29"), ("Las Vegas Grand Prix", "2026-11-22"), ("Abu Dhabi Grand Prix", "2025-12-07")],
    "f1-qualifying": [("Qatar Grand Prix Qualifying", "2026-11-28")],
    "epl-recent": [("Arsenal vs Chelsea", "2026-11-28"), ("Liverpool vs Manchester City", "2026-11-30"), ("Tottenham vs Newcastle", "2026-12-02")],
    "nba-recent": [("Lakers vs Celtics", "2026-12-01"), ("Knicks vs Heat", "2026-11-15")],
    "nfl-recent": [("Chiefs vs Bills", "2026-11-29"), ("Eagles vs Cowboys", "2026-11-30"), ("Packers vs Bears", "2026-11-22")],
    "boxing-recent": [("Boxing: Usyk vs Fury III", "2026-11-28")],
}
NAMES = {"ufc-recent": "UFC Recent", "ufc-upcoming": "UFC Upcoming", "f1-race": "F1 Race", "f1-qualifying": "F1 Qualifying",
         "epl-recent": "Premier League Recent", "nba-recent": "NBA Recent", "nfl-recent": "NFL Recent", "boxing-recent": "Boxing Recent"}
PREFIX = {k: k.split("-")[0] for k in EVENTS}

def manifest():
    cats = [{"type": "movie", "id": c, "name": NAMES[c], "extra": [{"name": "skip"}]} for c in EVENTS]
    return {"id": "community.serioussportsync", "version": "1.4.1", "name": "SeriousSportSync", "types": ["movie"],
            "catalogs": cats, "resources": ["catalog", "meta", "stream"], "idPrefixes": sorted({p + ":" for p in PREFIX.values()})}

def meta(c, i, name, day):
    return {"id": "%s:%s-%d" % (PREFIX[c], c, i), "type": "movie", "name": name, "poster": "", "posterShape": "landscape",
            "background": "", "releaseInfo": day}

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def send(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
        self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        LOG.write("GET %s\n" % self.path); LOG.flush()
        p = urlparse(self.path).path
        if p == "/sss/manifest.json": return self.send(200, manifest())
        if p.startswith("/sss/catalog/movie/"):
            rest = p[len("/sss/catalog/movie/"):-len(".json")]
            c, _, extra = rest.partition("/")
            if c not in EVENTS: return self.send(404, {"metas": []})
            metas = [meta(c, i, n, d) for i, (n, d) in enumerate(EVENTS[c])]
            skip = int(extra.split("=")[1]) if extra.startswith("skip=") else 0
            return self.send(200, {"metas": metas[skip:]})
        return self.send(404, {"message": "not found"})
    def do_POST(self):
        LOG.write("POST %s\n" % self.path); LOG.flush()
        p = urlparse(self.path).path
        if p == "/api/addonCollectionGet":
            return self.send(200, {"result": {"addons": [{"transportUrl": BASE + "/sss/manifest.json", "manifest": manifest()}]}})
        if p == "/api/datastoreGet": return self.send(200, {"result": []})
        return self.send(200, {"result": {}})

ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
