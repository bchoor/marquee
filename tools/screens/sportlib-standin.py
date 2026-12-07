#!/usr/bin/env python3
"""Stand-in sportlib API for tools/screens/tests/sports-download.sh (PR 339, Sports Download through sportlib).
Answers what marquee-server's server/internal/sportlib/sportlib.go asks, in sportlib's field names, behind X-Api-Key
"test" (anything else: 401):
  GET  /api/leagues                          Formula 1 (id 1), UFC (id 2)
  GET  /api/leagues/1/events?season=2025...  {"totalPages":1,"records":[...]}: Qatar Grand Prix - Race (160, Nov 30),
                                             Abu Dhabi Grand Prix - Qualifying (168, Dec 6) and - Race (169, Dec 7)
                                             (the stand-in replay is SerioussportSync's Abu Dhabi Grand Prix, 2025-12-07);
                                             other seasons and leagues: no records
  GET  /api/events/{id}                      the event (hasFile false; with the file on, event 169 has hasFile true and
                                             filePath "/data/sports/Formula 1/Season 2026/Abu.mkv", and the season list
                                             says hasFile but, as sportlib's does, no filePath)
  POST /api/event/{id}/search                {"results":[...]} as sportlib gives it: the whole season, so 5 releases,
                                             3 of the Abu Dhabi race, its qualifying and the Qatar race (the server must
                                             keep only the 3); EMPTY=1: no results
  POST /api/release/grab                     takes a release back whole (plus eventId); puts it in the queue, its
                                             progress climbing 10% at the grab, +3% a second, to 95% (state Downloading)
  GET  /api/queue                            the queue
  DELETE /api/queue/{id}                     takes it out
  GET  /state                                (not sportlib's) what was grabbed and deleted, for the test
  POST /test/file {"on": true|false}         (not sportlib's) event 169 has its file or not (FILE=1 starts it on)
Every call is logged to LOGFILE as "METHOD path" (grabs as "GRAB event guid title"); no keys are logged.
Usage: sportlib-standin.py PORT LOGFILE"""
import json, os, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

PORT = int(sys.argv[1]); LOG = open(sys.argv[2], "a")
EMPTY = os.environ.get("EMPTY") == "1"
FILE = {"on": os.environ.get("FILE") == "1"}   # event 169 imported (tools/screens/tests/sports-library.sh)
FILE_PATH = "/data/sports/Formula 1/Season 2026/Abu.mkv"
KEY = "test"

LEAGUES = [{"id": 1, "name": "Formula 1"}, {"id": 2, "name": "UFC"}]
EVENTS = {
    160: {"id": 160, "title": "Qatar Grand Prix - Race", "leagueName": "Formula 1", "leagueId": 1, "eventDate": "2025-11-30T16:00:00Z", "hasFile": False},
    168: {"id": 168, "title": "Abu Dhabi Grand Prix - Qualifying", "leagueName": "Formula 1", "leagueId": 1, "eventDate": "2025-12-06T14:00:00Z", "hasFile": False},
    169: {"id": 169, "title": "Abu Dhabi Grand Prix - Race", "leagueName": "Formula 1", "leagueId": 1, "eventDate": "2025-12-07T13:00:00Z", "hasFile": False},
}

def release(guid, title, size, protocol, seeders=None):
    r = {"guid": guid, "title": title, "indexer": "dlfileHydra2" if protocol == "feednet" else "Prowlarr", "indexerId": 1 if protocol == "feednet" else 2,
         "protocol": protocol, "size": size, "publishDate": "2025-12-08T10:00:00Z", "approved": True, "isBlocklisted": False, "rejections": [],
         "downloadUrl": "http://indexer.invalid/get/" + guid}
    if seeders is not None: r["seeders"] = seeders
    return r

# sportlib's search answers with the season's releases, not just the event's (live check on home-server, 2026-12-07)
RESULTS = [
    release("g-ad-2160", "Formula1.2025.Abu.Dhabi.Grand.Prix.2160p.WEB.h265-BILLIE", 15_700_000_000, "feednet"),
    release("g-ad-sky", "Formula.1.2025x24.Abu.Dhabi.Race.SkyF1UHD.4K-HLG", 40_900_000_000, "feednet"),
    release("g-ad-1080", "Formula1.2025.Abu.Dhabi.Grand.Prix.1080p.WEB.h264-GROUP", 6_100_000_000, "swarm", 40),
    release("g-ad-quali", "Formula1.2025.Abu.Dhabi.Grand.Prix.Qualifying.1080p.WEB.h264-GROUP", 3_200_000_000, "swarm", 25),
    release("g-qatar", "Formula1.2025.Qatar.Grand.Prix.2160p.WEB.h265-BILLIE", 15_000_000_000, "feednet"),
]

def event(e, full):
    """An event as sportlib answers it: 169 has its file when FILE is on; only the event itself says where"""
    e = dict(e)
    if e["id"] == 169 and FILE["on"]:
        e["hasFile"] = True
        if full: e["filePath"] = FILE_PATH
    return e

QUEUE = {}   # queue id -> {event, release, size, at}
STATE = {"grabs": [], "deleted": []}

def queue():
    out = []
    for qid, q in QUEUE.items():
        pct = min(95.0, 10.0 + 3.0 * (time.time() - q["at"]))
        out.append({"id": qid, "eventId": q["event"], "event": {"title": EVENTS[q["event"]]["title"]}, "title": q["release"]["title"],
                    "status": 1, "size": q["release"]["size"], "downloaded": q["release"]["size"] * pct / 100, "progress": pct,
                    "timeRemaining": "00:%02d:00" % max(1, int((95 - pct) / 3)), "protocol": q["release"]["protocol"],
                    "downloadClient": {"name": "SABnzbd" if q["release"]["protocol"] == "feednet" else "qBitswarm"}})
    return out

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def send(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
        self.end_headers(); self.wfile.write(b)
    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return json.loads(self.rfile.read(n) or b"{}") if n else {}
    def route(self, method):
        u = urlparse(self.path); p = u.path; q = parse_qs(u.query)
        LOG.write("%s %s\n" % (method, self.path)); LOG.flush()
        if p == "/state": return self.send(200, STATE)
        if method == "POST" and p == "/test/file":
            FILE["on"] = bool(self.body().get("on")); return self.send(200, FILE)
        if self.headers.get("X-Api-Key") != KEY: return self.send(401, {"message": "Unauthorized"})
        parts = p.strip("/").split("/")
        if method == "GET" and p == "/api/leagues": return self.send(200, LEAGUES)
        if method == "GET" and len(parts) == 4 and parts[:2] == ["api", "leagues"] and parts[3] == "events":
            season = q.get("season", [""])[0]
            recs = [event(e, False) for e in EVENTS.values() if str(e["leagueId"]) == parts[2] and e["eventDate"].startswith(season)] if season else []
            return self.send(200, {"totalPages": 1, "page": 1, "records": recs})
        if method == "GET" and len(parts) == 3 and parts[:2] == ["api", "events"] and parts[2].isdigit():
            e = EVENTS.get(int(parts[2]))
            return self.send(200, event(e, True)) if e else self.send(404, {"message": "Event not found"})
        if method == "POST" and len(parts) == 4 and parts[:2] == ["api", "event"] and parts[3] == "search":
            if int(parts[2]) not in EVENTS: return self.send(404, {"message": "Event not found"})
            time.sleep(1.5)   # a live search takes a while
            return self.send(200, {"results": [] if EMPTY else RESULTS})
        if method == "POST" and p == "/api/release/grab":
            b = self.body(); ev = b.get("eventId")
            r = next((r for r in RESULTS if r["guid"] == b.get("guid")), None)
            if r is None or ev not in EVENTS: return self.send(400, {"message": "unknown release"})
            LOG.write("GRAB %s %s %s\n" % (ev, r["guid"], r["title"])); LOG.flush()
            STATE["grabs"].append({"eventId": ev, "guid": r["guid"], "title": r["title"]})
            QUEUE[len(STATE["grabs"])] = {"event": ev, "release": r, "at": time.time()}
            return self.send(200, {"success": True})
        if method == "GET" and p == "/api/queue": return self.send(200, queue())
        if method == "DELETE" and len(parts) == 3 and parts[:2] == ["api", "queue"] and parts[2].isdigit():
            gone = QUEUE.pop(int(parts[2]), None)
            if gone: STATE["deleted"].append(int(parts[2]))
            return self.send(200 if gone else 404, {} if gone else {"message": "not in queue"})
        return self.send(404, {"message": "not found"})
    def do_GET(self): self.route("GET")
    def do_POST(self): self.route("POST")
    def do_DELETE(self): self.route("DELETE")

ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()
