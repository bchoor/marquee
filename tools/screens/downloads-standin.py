#!/usr/bin/env python3
"""Stand-in Marquee server with one download extension ("dl"), for tools/screens/tests/download-first.sh and replay-download.sh
(and sports-library.sh). It answers the server routes the app calls (marquee-server docs/extensions.md, "Download") and nothing
else of a real server, so the app is pointed at it with testServer.
  GET  /server.json                           {"name":"marquee-server","features":{}}
  GET  /events                                an event stream that stays open (no events)
  GET  /downloads/extensions                     [{"id":"dl","name":"Test downloads","kinds":["movie","episode","event"],"send":true}]
  GET  /downloads[?keys=a,b]                  {"queue":[Entry]}: every download, or those whose key or item is in keys
  GET  /extensions/dl/download/item?...          {"item":{"id","title","state","has_file"}} for a film (id m-<imdb>), an episode
                                              (e-<imdb>-<season>-<episode>) or the replay of 2025-12-07 "Abu Dhabi Grand Prix"
                                              (id 169; has_file when FILE is on); anything else: 404
  GET  /extensions/dl/download/releases?item=    {"releases":[...]} after a 1.5 s search: for 169 three releases of the race and one
                                              the extension rejected (the qualifying); EMPTY=1: none
  POST /extensions/dl/download/grab              {"item","release"}: queues it, its percent 10 at the grab, +3 a second, to 95
  POST /extensions/dl/download/send              {"item","stream"}: queues the stream by its info hash at 0%
  DELETE /extensions/dl/download/queue/{key}     cancels (404 when it holds nothing)
  DELETE /extensions/dl/download/item/{item}     removes the item and its files (event 169 has no file after it)
  GET  /extensions/dl/stremio/manifest.json      the extension as an add-on, and .../stream/movie/dl:169.json: one stream of the replay
  GET  /resolve/<hash>/...                    302 to the film (argv[3]) once the stream's percent is 100, else 404
  GET  /set?hash=<40 hex>&p=<0-100>           (test only) a stream's percent; 100 marks it ready
  GET  /state                                 (test only) {"grabs":[...],"sends":[...],"deleted":[...],"removed":[...]}
  POST /test/file {"on": true|false}          (test only) event 169 has its file or not (FILE=1 starts it on)
Every call is logged to LOGFILE as "METHOD path" (grabs as "GRAB item release title", sends as "SEND item key"); stream
links and bodies are never logged.
KINDS=movie (or any comma list) limits the kinds the extension takes (sports-page.sh: no events).
DEMO_FILM="tt2285752|Tears of Steel|Tears.of.Steel.2012" (README clip, tools/demo): that film's releases carry its name, a grab
of it downloads at a home line's speed (25 to 60 MB/s, changing a little every second; the maintainer, 2026-12-09: "675 megabytes per
second just doesn't make sense"), its percent and time left following from its size, and once at 100% it is "ready" with its
file, and DEMO_DONE (a path) is written then, so the stand-in Jellyfin (its DEMO_DONE) lists the film in the library.
  GET  /test/jump?s=<seconds>                 (test only) moves every demo download that many seconds on, so a clip can cut the
                                              wait (shown in the clip as a time jump) without speeding the numbers up EXTENSION_NAME: the name the extension gives (default "Test downloads").
Usage: downloads-standin.py PORT LOGFILE [FILM_URL]"""
import json, math, os, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs, unquote

PORT = int(sys.argv[1]); LOG = open(sys.argv[2], "a")
FILM = sys.argv[3] if len(sys.argv) > 3 else "http://10.0.2.2:8096/film.mp4"
EMPTY = os.environ.get("EMPTY") == "1"
FILE = {"on": os.environ.get("FILE") == "1"}   # event 169 downloaded (tools/screens/tests/sports-library.sh)
EXTENSION = {"id": "dl", "name": os.environ.get("EXTENSION_NAME", "Test downloads"), "kinds": os.environ.get("KINDS", "movie,episode,event").split(","), "send": True}

def release(rid, title, size, quality, source, peers, rejected=False, reason=""):
    return {"id": rid, "title": title, "size": size, "quality": quality, "age_h": 20, "peers": peers, "source": source,
            "rejected": rejected, "reason": reason}

EVENT_RELEASES = [
    release("r-ad-2160", "Formula1.2025.Abu.Dhabi.Grand.Prix.2160p.WEB.h265-BILLIE", 15_700_000_000, "WEBDL-2160p", "Indexer One", -1),
    release("r-ad-sky", "Formula.1.2025x24.Abu.Dhabi.Race.SkyF1UHD.4K-HLG", 40_900_000_000, "HDTV-2160p", "Indexer One", -1),
    release("r-ad-1080", "Formula1.2025.Abu.Dhabi.Grand.Prix.1080p.WEB.h264-GROUP", 6_100_000_000, "WEBDL-1080p", "Indexer Two", 40),
    release("r-ad-quali", "Formula1.2025.Abu.Dhabi.Grand.Prix.Qualifying.1080p.WEB.h264-GROUP", 3_200_000_000, "WEBDL-1080p", "Indexer Two", 25,
            True, "that is the qualifying"),
]
MOVIE_RELEASES = [
    release("r-film-2160", "Film.2160p.UHD.BluRay.REMUX.HDR.mkv", 58_000_000_000, "Remux-2160p", "Indexer One", -1),
    release("r-film-1080", "Film.1080p.BluRay.x264-GROUP.mkv", 9_000_000_000, "Bluray-1080p", "Indexer Two", 31),
    release("r-film-720", "Film.720p.WEB.x264-GROUP.mkv", 3_000_000_000, "WEBDL-720p", "Indexer Two", 12),
]
EPISODE_RELEASES = [
    release("r-ep-1080", "Show.S01E02.1080p.WEB.h264-GROUP.mkv", 2_000_000_000, "WEBDL-1080p", "Indexer One", -1),
    release("r-ep-720", "Show.S01E02.720p.WEB.h264-GROUP.mkv", 900_000_000, "WEBDL-720p", "Indexer Two", 8),
]
TITLES = {"169": "Abu Dhabi Grand Prix - Race"}
DEMO = os.environ.get("DEMO_FILM", "").split("|") if os.environ.get("DEMO_FILM") else []
DEMO_DONE = os.environ.get("DEMO_DONE", "")
if DEMO:
    TITLES["m-" + DEMO[0]] = DEMO[1]
    MOVIE_RELEASES = [dict(r, title=r["title"].replace("Film", DEMO[2]), id=r["id"]) for r in MOVIE_RELEASES]

STREAMS = {}   # info hash -> percent (set by /set, started by send)
GRABS = {}     # queue key -> {"item", "release", "at"}
STATE = {"grabs": [], "sends": [], "deleted": [], "removed": []}

def demo_item(item): return bool(DEMO) and item == "m-" + DEMO[0]

JUMP = [0.0]   # seconds added by /test/jump

def demo_speed(e):
    # bytes a second, e seconds after the grab: about 42 MB/s, between about 25 and 60
    return 42e6 + 12e6 * math.sin(0.7 * e) + 6e6 * math.sin(1.9 * e)

def demo_done(e):
    # bytes after e seconds: demo_speed summed (its integral)
    return 42e6 * e + 12e6 / 0.7 * (1 - math.cos(0.7 * e)) + 6e6 / 1.9 * (1 - math.cos(1.9 * e))

def demo_elapsed(g): return time.time() - g["at"] + JUMP[0]

def pct_of(g):
    if demo_item(g["item"]):
        p = min(100.0, 100.0 * demo_done(demo_elapsed(g)) / g["release"]["size"])
        if p >= 100 and DEMO_DONE and not os.path.exists(DEMO_DONE): open(DEMO_DONE, "w").write(g["item"])
        return p
    return min(95.0, 10.0 + 3.0 * (time.time() - g["at"]))

def entry(key, item, title, pct, size, state, speed, peers, g=None):
    left = 100 - pct
    eta = int(left * 30)
    if g is not None and demo_item(item):
        # the demo: the speed of this second, and the time left at about the average speed
        speed = int(demo_speed(demo_elapsed(g))); eta = int(size * left / 100 / 42e6)
    return {"extension": "dl", "key": key, "item": item, "title": title, "percent": round(pct, 1), "speed": 0 if state == "ready" else speed,
            "eta_s": 0 if state == "ready" else eta, "size": size, "done": int(size * pct / 100), "state": state,
            "peers": peers, "cancel_in_s": -1}

def queue():
    out = []
    for h, p in STREAMS.items():
        out.append(entry(h, "", "Film", p, 4_000_000_000, "ready" if p >= 100 else ("queued" if p <= 0 else "downloading"), 18_000_000, 12))
    for k, g in GRABS.items():
        pct = pct_of(g)
        out.append(entry(k, g["item"], TITLES.get(g["item"], g["item"]), pct, g["release"]["size"], "ready" if pct >= 100 else "downloading", 40_000_000, -1, g))
    return out

def item_state(item):
    if item == "169" and FILE["on"]: return "ready"
    if demo_item(item) and any(g["item"] == item and pct_of(g) >= 100 for g in GRABS.values()): return "ready"
    return "downloading" if any(g["item"] == item for g in GRABS.values()) else "missing"

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def send(self, code, obj, ctype="application/json"):
        b = obj if isinstance(obj, bytes) else json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(b)))
        self.end_headers(); self.wfile.write(b)
    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return json.loads(self.rfile.read(n) or b"{}") if n else {}
    def route(self, method):
        u = urlparse(self.path); p = u.path; q = parse_qs(u.query)
        # the path only: a stream link and a query can hold a key
        LOG.write("%s %s\n" % (method, p)); LOG.flush()
        parts = p.strip("/").split("/")
        if p == "/state": return self.send(200, STATE)
        if p == "/server.json": return self.send(200, {"name": "marquee-server", "features": {}})
        if p == "/events":
            self.send_response(200); self.send_header("Content-Type", "text/event-stream"); self.end_headers()
            try:
                while True:
                    self.wfile.write(b": ping\n\n"); self.wfile.flush(); time.sleep(5)
            except Exception:
                return
        if method == "POST" and p == "/test/file":
            FILE["on"] = bool(self.body().get("on")); return self.send(200, FILE)
        if p == "/test/jump":
            JUMP[0] += float(q.get("s", ["0"])[0]); return self.send(200, {"jump_s": JUMP[0]})
        if p == "/set":
            h = q["hash"][0].lower(); STREAMS[h] = float(q.get("p", ["0"])[0]); return self.send(200, {"ok": True, h: STREAMS[h]})
        if p.startswith("/resolve/"):
            h = next((s.lower() for s in parts if len(s) == 40), "")
            STREAMS.setdefault(h, 0.0)
            if STREAMS[h] >= 100:
                self.send_response(302); self.send_header("Location", FILM); self.send_header("Content-Length", "0"); self.end_headers(); return
            return self.send(404, b"downloading", "text/plain")
        if method == "GET" and p == "/downloads/extensions": return self.send(200, [EXTENSION])
        if method == "GET" and p == "/downloads":
            keys = [k for k in q.get("keys", [""])[0].split(",") if k]
            return self.send(200, {"queue": [e for e in queue() if not keys or e["key"].lower() in keys or e["item"] in keys]})
        if parts[:3] == ["extensions", "dl", "stremio"]:
            if p.endswith("/manifest.json"):
                return self.send(200, {"id": "dl", "name": EXTENSION["name"], "version": "1", "types": ["movie"], "resources": ["stream"], "idPrefixes": ["dl:"], "catalogs": []})
            if len(parts) > 5 and parts[3] == "stream" and unquote(parts[5]).startswith("dl:169"):
                return self.send(200, {"streams": [{"name": "Test downloads\n1080p", "title": "Abu.Dhabi.Grand.Prix.2025.1080p.WEB.mkv\n💾 6 GB", "url": FILM,
                                                    "behaviorHints": {"filename": "Abu.Dhabi.Grand.Prix.2025.1080p.WEB.mkv"}}]})
            return self.send(200, {"streams": []})
        if parts[:3] == ["extensions", "dl", "download"] and len(parts) >= 4:
            op = parts[3]
            if method == "GET" and op == "item":
                if q.get("event"):
                    ok = q.get("day", [""])[0] == "2025-12-07" and q.get("name", [""])[0].startswith("Abu Dhabi Grand Prix")
                    iid = "169" if ok else ""
                elif q.get("season") and q.get("episode") and q.get("imdb"):
                    iid = "e-%s-%s-%s" % (q["imdb"][0], q["season"][0], q["episode"][0])
                elif q.get("imdb") or q.get("tmdb"):
                    iid = "m-" + (q.get("imdb") or q.get("tmdb"))[0]
                else:
                    iid = ""
                if not iid: return self.send(404, {"error": "no item"})
                return self.send(200, {"item": {"id": iid, "title": TITLES.get(iid, iid), "state": item_state(iid), "has_file": (iid == "169" and FILE["on"]) or (demo_item(iid) and item_state(iid) == "ready")}})
            if method == "GET" and op == "releases":
                time.sleep(1.5)   # a live search takes a while
                iid = q.get("item", [""])[0]
                rel = [] if EMPTY else EVENT_RELEASES if iid == "169" else EPISODE_RELEASES if iid.startswith("e-") else MOVIE_RELEASES
                return self.send(200, {"releases": rel})
            if method == "POST" and op == "grab":
                b = self.body(); item = b.get("item", "")
                r = next((r for r in EVENT_RELEASES + MOVIE_RELEASES + EPISODE_RELEASES if r["id"] == b.get("release")), None)
                if r is None or not item: return self.send(400, {"error": "unknown release"})
                LOG.write("GRAB %s %s %s\n" % (item, r["id"], r["title"])); LOG.flush()
                STATE["grabs"].append({"item": item, "release": r["id"], "title": r["title"]})
                GRABS["q%d" % len(STATE["grabs"])] = {"item": item, "release": r, "at": time.time()}
                return self.send(200, {"queued": True})
            if method == "POST" and op == "send":
                b = self.body(); s = b.get("stream") or {}
                h = (s.get("infoHash") or "").lower()
                if len(h) != 40: return self.send(400, {"error": "no key in that stream"})
                LOG.write("SEND %s %s\n" % (b.get("item", ""), h)); LOG.flush()
                STATE["sends"].append({"item": b.get("item", ""), "key": h})
                STREAMS.setdefault(h, 0.0)
                return self.send(200, {"queued": True, "to": EXTENSION["name"]})
            if method == "DELETE" and op == "queue" and len(parts) == 5:
                key = unquote(parts[4]); gone = STREAMS.pop(key.lower(), None) is not None or GRABS.pop(key, None) is not None
                if gone: STATE["deleted"].append(key)
                return self.send(200 if gone else 404, {"ok": True} if gone else {"error": "not in the queue"})
            if method == "DELETE" and op == "item" and len(parts) == 5:
                iid = unquote(parts[4])
                for k in [k for k, g in GRABS.items() if g["item"] == iid]: GRABS.pop(k)
                if iid == "169": FILE["on"] = False
                STATE["removed"].append(iid)
                return self.send(200, {"ok": True})
        return self.send(404, {"error": "not found"})
    def do_GET(self): self.route("GET")
    def do_POST(self): self.route("POST")
    def do_DELETE(self): self.route("DELETE")

ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
