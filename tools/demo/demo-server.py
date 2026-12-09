#!/usr/bin/env python3
"""Open-film demo add-ons for README clips (Bikram, 2026-12-09: "we should not use any copyrighted material when possible").
Everything shown comes from Blender's open movies (Creative Commons Attribution), fetched by tools/demo/prep.sh.
One port answers as:
- a stand-in account API (POST /api/addonCollectionGet): the app, launched with --es testStremio <base>/api, lists the three add-ons below
- /films/: catalogs (Open movies, Recently added) and each film's details
- /a/ and /b/: two stream add-ons; each film's sources are split between them, /b/ answering 2 s later
- /media/<file>: the films, with byte ranges; /art/<file>: posters and backdrops cut from the films' own frames
Usage: demo-server.py PORT DEMO_DIR (DEMO_DIR holds media/ and art/ from prep.sh)"""
import json, os, re, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(sys.argv[1]); DIR = os.path.abspath(sys.argv[2])
BASE = os.environ.get("DEMO_BASE", "http://10.0.2.2:%d" % PORT)

# id: (name, year, minutes, genres, description, [(resolution, file, release name)])
FILMS = {
    "openfilm:bbb": ("Big Buck Bunny", 2008, 10, ["Animation", "Comedy"],
        "A gentle giant rabbit has had enough of three bullies in his forest, and plans a comic revenge. Blender Foundation open movie (CC BY 3.0).",
        [("2160p", "bbb_sunflower_2160p_30fps_normal.mp4", "Big.Buck.Bunny.2008.2160p.WEB.H264.mp4"),
         ("1080p", "bbb_sunflower_1080p_30fps_normal.mp4", "Big.Buck.Bunny.2008.1080p.WEB.H264.mp4"),
         ("720p", "big_buck_bunny_720p_h264.mov", "Big.Buck.Bunny.2008.720p.H264.mov")]),
    "openfilm:sintel": ("Sintel", 2010, 15, ["Animation", "Fantasy"],
        "A lone girl searches a harsh land for the baby dragon she once raised. Blender Foundation open movie (CC BY 3.0).",
        [("1080p", "Sintel.2010.1080p.mkv", "Sintel.2010.1080p.H264.mkv"),
         ("720p", "Sintel.2010.720p.mkv", "Sintel.2010.720p.H264.mkv")]),
    "openfilm:tos": ("Tears of Steel", 2012, 12, ["Science Fiction"],
        "In a future Amsterdam, a group of scientists tries to rescue the world from destructive robots. Blender Foundation open movie (CC BY 3.0).",
        [("1080p", "tears_of_steel_1080p.mov", "Tears.of.Steel.2012.1080p.H264.mov"),
         ("720p", "tears_of_steel_720p.mov", "Tears.of.Steel.2012.720p.H264.mov")]),
    "openfilm:ed": ("Elephants Dream", 2006, 11, ["Animation", "Science Fiction"],
        "Two men explore a vast, strange machine that one of them believes he controls. The first Blender open movie (CC BY 2.5).",
        [("720p", "elephantsdream-720-h264-st-aac.mov", "Elephants.Dream.2006.720p.H264.mov"),
         ("576p", "elephantsdream-1024-h264-st-aac.mov", "Elephants.Dream.2006.576p.H264.mov")]),
}
# credits as text only (no photos): (starring, director)
PEOPLE = {"openfilm:bbb": ([], "Sacha Goedegebure"),
          "openfilm:sintel": (["Halina Reijn", "Thom Hoffman"], "Colin Levy"),
          "openfilm:tos": (["Derek de Lint", "Sergio Hasselbaink", "Rogier Schippers", "Vanja Rukavina", "Denise Rebergen"], "Ian Hubert"),
          "openfilm:ed": (["Tygo Gernandt", "Cas Jansen"], "Bassam Kurdali")}
# DEMO_IMDB=1: the films answer under their real IMDb ids, so TMDB-backed screens (Like these) can use them as seeds
IMDB = {"openfilm:bbb": "tt1254207", "openfilm:sintel": "tt1727587", "openfilm:tos": "tt2285752", "openfilm:ed": "tt0807840"}
USE_IMDB = os.environ.get("DEMO_IMDB") == "1"
def out_id(fid): return IMDB[fid] if USE_IMDB else fid
def in_id(x): return next((k for k, v in IMDB.items() if v == x), x)
ORDER = {"open": ["openfilm:bbb", "openfilm:sintel", "openfilm:tos", "openfilm:ed"],
         "recent": ["openfilm:tos", "openfilm:sintel", "openfilm:bbb", "openfilm:ed"]}

def art(fid, kind): return "%s/art/%s-%s.jpg" % (BASE, fid.split(":")[1], kind)

def meta(fid):
    n, y, mins, g, d, _ = FILMS[fid]
    return {"id": out_id(fid), "type": "movie", "name": n, "releaseInfo": str(y), "year": y, "runtime": "%d min" % mins, "genres": g,
            "description": d, "poster": art(fid, "poster"), "background": art(fid, "backdrop"),
            "cast": PEOPLE[fid][0], "director": [PEOPLE[fid][1]]}

def manifest(key):
    common = {"version": "1.0.0", "types": ["movie"], "idPrefixes": ["tt" if USE_IMDB else "openfilm:"]}
    if key == "films":
        return dict(common, id="demo.films", name="Open Films", resources=["catalog", "meta"],
                    catalogs=[{"type": "movie", "id": "open", "name": "Open"}, {"type": "movie", "id": "recent", "name": "Recently added"},
                              {"type": "movie", "id": "search", "name": "Open Films", "extra": [{"name": "search", "isRequired": True}]}])
    return dict(common, id="demo." + key, name="Demo Source " + key.upper(), resources=["stream"], catalogs=[])

def streams(key, fid):
    out = []
    for i, (res, f, rel) in enumerate(FILMS[fid][5]):
        if (i % 2 == 0) != (key == "a"): continue  # a: 1st, 3rd…; b: 2nd…
        p = os.path.join(DIR, "media", f)
        if not os.path.exists(p): continue
        size = os.path.getsize(p)
        out.append({"url": "%s/media/%s" % (BASE, f), "name": "Demo %s\n%s" % (key.upper(), res),
                    "title": "%s\n\U0001F4BE %.2f GB" % (rel, size / 1e9) if size > 1e9 else "%s\n\U0001F4BE %d MB" % (rel, size // 1000000),
                    "behaviorHints": {"filename": rel, "videoSize": size}})
    return out

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass

    def send_json(self, body, code=200):
        b = json.dumps(body).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b))); self.send_header("Access-Control-Allow-Origin", "*"); self.end_headers()
        if self.command != "HEAD": self.wfile.write(b)

    def send_file(self, path, ctype):
        if not os.path.isfile(path): return self.send_json({"error": "not found"}, 404)
        size = os.path.getsize(path); start, end = 0, size - 1
        m = re.match(r"bytes=(\d*)-(\d*)", self.headers.get("Range", ""))
        if m:
            if m.group(1): start = int(m.group(1)); end = int(m.group(2)) if m.group(2) else size - 1
            else: start = max(0, size - int(m.group(2)))
            end = min(end, size - 1)
            if start > end: self.send_response(416); self.send_header("Content-Range", "bytes */%d" % size); self.send_header("Content-Length", "0"); self.end_headers(); return
            # a cold source (DEMO_TAIL_DELAY seconds): a read in the last tenth of a film, where an index at the end lives,
            # waits that long, so the player's index read and the stats panel's "Reading the film's index" can be seen
            if start > size * 0.9 and "/media/" in self.path: time.sleep(float(os.environ.get("DEMO_TAIL_DELAY", "0")))
            self.send_response(206); self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
        else: self.send_response(200)
        self.send_header("Content-Type", ctype); self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1)); self.end_headers()
        if self.command == "HEAD": return
        with open(path, "rb") as f:
            f.seek(start); left = end - start + 1
            try:
                while left > 0:
                    chunk = f.read(min(262144, left))
                    if not chunk: break
                    self.wfile.write(chunk); left -= len(chunk)
            except (BrokenPipeError, ConnectionResetError): pass

    def do_HEAD(self): self.do_GET()

    def do_GET(self):
        p = self.path.split("?")[0]
        m = re.match(r"^/(films|a|b)/manifest\.json$", p)
        if m: return self.send_json(manifest(m.group(1)))
        m = re.match(r"^/films/catalog/movie/(\w+)\.json$", p)
        if m and m.group(1) in ORDER: return self.send_json({"metas": [meta(i) for i in ORDER[m.group(1)]]})
        m = re.match(r"^/films/catalog/movie/search/search=([^/]*)\.json$", p)
        if m:
            from urllib.parse import unquote
            q = unquote(m.group(1)).lower().split()
            hit = [i for i in ORDER["open"] if all(w in " ".join([FILMS[i][0]] + FILMS[i][3] + PEOPLE[i][0] + [PEOPLE[i][1]]).lower() for w in q)]
            return self.send_json({"metas": [meta(i) for i in hit]})
        m = re.match(r"^/films/meta/movie/(openfilm:\w+|tt\d+)\.json$", p)
        if m and in_id(m.group(1)) in FILMS: return self.send_json({"meta": meta(in_id(m.group(1)))})
        m = re.match(r"^/(a|b)/stream/movie/(openfilm:\w+|tt\d+)\.json$", p)
        if m and in_id(m.group(2)) in FILMS:
            if m.group(1) == "b": time.sleep(2)
            return self.send_json({"streams": streams(m.group(1), in_id(m.group(2)))})
        m = re.match(r"^/media/([\w.\-]+)$", p)
        if m: return self.send_file(os.path.join(DIR, "media", m.group(1)), "video/mp4" if p.endswith(".mp4") else "video/x-matroska" if p.endswith(".mkv") else "video/quicktime")
        m = re.match(r"^/art/([\w.\-]+\.jpg)$", p)
        if m: return self.send_file(os.path.join(DIR, "art", m.group(1)), "image/jpeg")
        return self.send_json({"error": "not found"}, 404)

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0) or 0)
        if n: self.rfile.read(n)
        if self.path.endswith("/addonCollectionGet"):
            return self.send_json({"result": {"addons": [{"transportUrl": "%s/%s/manifest.json" % (BASE, k), "manifest": manifest(k)} for k in ("films", "a", "b")]}})
        if self.path.endswith("/datastoreGet"): return self.send_json({"result": []})
        return self.send_json({"result": {"success": True}})

ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
