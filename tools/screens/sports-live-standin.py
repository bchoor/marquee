#!/usr/bin/env python3
"""Stand-in Stremio API for tools/screens/tests/sports-live.sh and sports-panels.sh (PANELS=1), with two add-ons:
- SerioussportSync (community.serioussportsync): serves ufc-recent and f1-race only (the other leagues turned off
  in SSS), two past events each; the app's folders must be exactly these.
- Nuvio Live Sports (community.nuvio.live-sports): its own ids and shape (src/manifest.js, src/catalog.js
  mapMatchToMetaPreview): type tv, ids nuvio_sport_*, names prefixed "🔴 LIVE: " / "⏱️ ", genres [CATEGORY],
  releaseInfo LIVE / 24/7 / a time, released = the start (ISO). nuvio_sports_live holds two live games and one 24/7
  network (never shown); nuvio_sports_upcoming holds one game starting in 10 minutes (Later today) and one in 30 hours
  (never shown). Every live event's stream is the HLS playlist /media/live.m3u8 here (made by the test with ffmpeg, as the
  real add-on hands over HLS; a small .mp4 would be judged a fake file by the player).
With PANELS=1 in the environment (sports-panels.sh): nuvio_sports_live holds 150 events served 100 a page (Stremio's
skip): page 1 Basketball 60 (Lakers @ Celtics first) and American Football 40, page 2 Soccer 30, Curling 19 (a made-up
sport the app can only know from the events) and one 24/7 network; nuvio_sports_upcoming holds Warriors @ Suns in 10
minutes, Packers @ Bears in 24 hours (tomorrow) and a Tennis match in 3 days (out of range: Tennis must not be listed).
With DETAIL=1 (sports-page.sh) it also answers as real SSS does for an event's page (/sss/meta/movie/<id>.json: type movie,
a 1280x720 background served from MEDIA_DIR/event.png, logo = MEDIA_DIR/blank.png (a transparent image), genres the league,
country, releaseInfo the day, no imdb_id), lists a Cinemeta-like add-on with one film (tt0111161, background
MEDIA_DIR/film.png, logo MEDIA_DIR/film-logo.png; its streams: none), and is a Marquee server with Radarr (/server.json; its /radarr routes are absent, so the film's
Download shows as it does when Radarr hasn't the film).
Usage: sports-live-standin.py PORT LOGFILE MEDIA_DIR"""
import datetime, json, os, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, unquote

PORT = int(sys.argv[1]); LOG = open(sys.argv[2], "a"); MEDIA = sys.argv[3]
BASE = "http://10.0.2.2:%d" % PORT
NOW = datetime.datetime.now(datetime.timezone.utc)
iso = lambda d: d.strftime("%Y-%m-%dT%H:%M:%S.000Z")

SSS = {"ufc-recent": [("UFC 334", "2026-11-29"), ("UFC 322", "2025-11-15")],
       "f1-race": [("Qatar Grand Prix", "2026-11-29"), ("Abu Dhabi Grand Prix", "2025-12-07")]}

SSS_NAMES = {"ufc-recent": "UFC Recent", "f1-race": "F1 Race"}  # SSS's own catalog names (lib/promotions.js)

def sss_manifest():
    return {"id": "community.serioussportsync", "version": "1.4.1", "name": "SeriousSportSync", "types": ["movie"],
            "catalogs": [{"type": "movie", "id": c, "name": SSS_NAMES[c], "extra": [{"name": "skip"}]} for c in SSS],
            "resources": ["catalog", "meta", "stream"], "idPrefixes": ["ufc:", "f1:"]}

def live_meta(i, name, cat, info, prefix, start):
    return {"id": "nuvio_sport_%s" % i, "type": "tv", "name": prefix + name, "genres": [cat], "poster": "",
            "posterShape": "landscape", "background": "", "releaseInfo": info, "released": iso(start),
            "description": "stand-in"}

LIVE = {
    "nuvio_sports_live": [live_meta("lal-bos", "Lakers @ Celtics", "BASKETBALL", "LIVE", "🔴 LIVE: ", NOW - datetime.timedelta(hours=1)),
                          live_meta("buf-kc", "Bills @ Chiefs", "AMERICAN FOOTBALL", "LIVE", "🔴 LIVE: ", NOW - datetime.timedelta(minutes=40)),
                          live_meta("espn", "ESPN", "NETWORKS", "24/7", "📺 ", NOW - datetime.timedelta(days=1))],
    "nuvio_sports_upcoming": [live_meta("gsw-phx", "Warriors @ Suns", "BASKETBALL", "soon", "⏱️ ", NOW + datetime.timedelta(minutes=10)),
                              live_meta("gb-chi", "Packers @ Bears", "AMERICAN FOOTBALL", "tomorrow", "⏱️ ", NOW + datetime.timedelta(hours=30))],
}

if os.environ.get("PANELS") == "1":
    ago = NOW - datetime.timedelta(minutes=30)
    games = [live_meta("lal-bos", "Lakers @ Celtics", "BASKETBALL", "LIVE", "🔴 LIVE: ", ago)]
    games += [live_meta("bk%d" % i, "Basketball game %d" % i, "BASKETBALL", "LIVE", "🔴 LIVE: ", ago) for i in range(2, 61)]
    games += [live_meta("af%d" % i, "American Football game %d" % i, "AMERICAN FOOTBALL", "LIVE", "🔴 LIVE: ", ago) for i in range(1, 41)]
    games += [live_meta("sc%d" % i, "Soccer game %d" % i, "SOCCER", "LIVE", "🔴 LIVE: ", ago) for i in range(1, 31)]
    games += [live_meta("cu%d" % i, "Curling game %d" % i, "CURLING", "LIVE", "🔴 LIVE: ", ago) for i in range(1, 20)]
    games += [live_meta("espn", "ESPN", "NETWORKS", "24/7", "📺 ", NOW - datetime.timedelta(days=1))]
    LIVE = {"nuvio_sports_live": games,
            "nuvio_sports_upcoming": [live_meta("gsw-phx", "Warriors @ Suns", "BASKETBALL", "soon", "⏱️ ", NOW + datetime.timedelta(minutes=10)),
                                      live_meta("gb-chi", "Packers @ Bears", "AMERICAN FOOTBALL", "tomorrow", "⏱️ ", NOW + datetime.timedelta(hours=24)),
                                      live_meta("ten", "Tennis final", "TENNIS", "later", "⏱️ ", NOW + datetime.timedelta(days=3))]}

def page(metas, path):
    """Stremio's skip: /catalog/tv/<id>/skip=N.json; 100 a page, as the real add-on (src/catalog.js)"""
    rest = path[:-len(".json")].partition("/")[2]
    skip = int(rest.split("skip=")[1].split("&")[0]) if "skip=" in rest else 0
    return metas[skip:skip + 100]

def live_manifest():
    return {"id": "community.nuvio.live-sports", "version": "3.1.3", "name": "🏆 Nuvio Live Sports", "types": ["tv", "series", "channel"],
            "catalogs": [{"type": "tv", "id": c, "name": c, "extra": [{"name": "search", "isRequired": False}, {"name": "skip"}]} for c in LIVE],
            "resources": ["catalog", "meta", "stream"], "idPrefixes": ["nuvio_sport_"]}

DETAIL = os.environ.get("DETAIL") == "1"
SSS_META = {"f1:AbuDhabiGrandPrix": {"name": "Abu Dhabi Grand Prix", "genres": ["Formula 1"], "country": "United Arab Emirates",
                                     "releaseInfo": "2025-12-07", "description": "Round 24 of the 2025 Formula 1 season at Yas Marina."}}

def sss_meta(i):
    m = SSS_META.get(i)
    if m is None: return None
    return dict(m, id=i, type="movie", poster=BASE + "/media/event.png", posterShape="landscape",
                background=BASE + "/media/event.png", logo=BASE + "/media/blank.png")

def film_manifest():
    return {"id": "com.linvo.cinemeta", "version": "3.0.13", "name": "Cinemeta", "types": ["movie", "series"], "catalogs": [],
            "resources": ["meta", "stream"], "idPrefixes": ["tt"]}

FILM = {"id": "tt0111161", "imdb_id": "tt0111161", "type": "movie", "name": "The Shawshank Redemption", "year": "1994",
        "releaseInfo": "1994", "genres": ["Drama"], "runtime": "142 min", "imdbRating": "9.3", "country": "United States",
        "description": "Two imprisoned men bond over a number of years.", "director": ["Frank Darabont"],
        "cast": ["Tim Robbins", "Morgan Freeman"], "poster": BASE + "/media/film.png", "background": BASE + "/media/film.png",
        "logo": BASE + "/media/film-logo.png"}

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def send(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
        self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        LOG.write("GET %s\n" % self.path); LOG.flush()
        p = unquote(urlparse(self.path).path)
        if p.startswith("/media/"):
            name = os.path.basename(p)
            f = os.path.join(MEDIA, name)
            kind = {".m3u8": "application/vnd.apple.mpegurl", ".ts": "video/mp2t", ".png": "image/png"}.get(os.path.splitext(name)[1])
            if kind is None or not os.path.isfile(f): return self.send(404, {})
            data = open(f, "rb").read()
            self.send_response(200)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)
            return
        if p == "/sss/manifest.json": return self.send(200, sss_manifest())
        if p.startswith("/sss/catalog/movie/"):
            c = p[len("/sss/catalog/movie/"):-len(".json")].partition("/")[0]
            if c not in SSS or "skip=" in p: return self.send(200, {"metas": []})
            # sports-fresh.sh: once MEDIA_DIR/ufc-new exists, SSS has a new UFC event (yesterday)
            events = list(SSS[c])
            if c == "ufc-recent" and os.path.exists(os.path.join(MEDIA, "ufc-new")):
                events.insert(0, ("UFC 335", (NOW - datetime.timedelta(days=1)).strftime("%Y-%m-%d")))
            return self.send(200, {"metas": [{"id": "%s:%s" % (c.split("-")[0], n.replace(" ", "")), "type": "movie", "name": n, "poster": "",
                                              "posterShape": "landscape", "background": "", "releaseInfo": d} for n, d in events]})
        if DETAIL and p.startswith("/sss/meta/movie/"):
            m = sss_meta(p[len("/sss/meta/movie/"):-len(".json")])
            return self.send(200, {"meta": m}) if m else self.send(404, {"message": "not found"})
        if DETAIL and p == "/film/manifest.json": return self.send(200, film_manifest())
        if DETAIL and p.startswith("/film/meta/movie/tt0111161"): return self.send(200, {"meta": FILM})
        if DETAIL and p.startswith("/film/stream/"): return self.send(200, {"streams": []})
        if DETAIL and p == "/server.json": return self.send(200, {"name": "marquee-server", "features": {"radarr": True}})
        if p == "/live/manifest.json": return self.send(200, live_manifest())
        if p.startswith("/live/catalog/tv/"):
            c = p[len("/live/catalog/tv/"):-len(".json")].partition("/")[0]
            # sports-following.sh: gsw-live moves Warriors @ Suns from upcoming to live (at the end); lal-over ends Lakers @ Celtics
            metas = list(LIVE.get(c, []))
            if os.path.exists(os.path.join(MEDIA, "gsw-live")):
                gsw = [m for m in LIVE["nuvio_sports_upcoming"] if m["id"] == "nuvio_sport_gsw-phx"]
                if c == "nuvio_sports_upcoming": metas = [m for m in metas if m["id"] != "nuvio_sport_gsw-phx"]
                if c == "nuvio_sports_live": metas = metas + [dict(g, name=g["name"].replace("⏱️ ", "🔴 LIVE: "), releaseInfo="LIVE") for g in gsw]
            if os.path.exists(os.path.join(MEDIA, "lal-over")) and c == "nuvio_sports_live":
                metas = [m for m in metas if m["id"] != "nuvio_sport_lal-bos"]
            return self.send(200, {"metas": page(metas, p[len("/live/catalog/tv/"):])})
        if p.startswith("/live/stream/tv/nuvio_sport_"):
            return self.send(200, {"streams": [{"name": "Stand-in HD", "title": "Stand-in live feed", "url": BASE + "/media/live.m3u8"}]})
        if p.startswith("/sss/stream/") or p.startswith("/live/stream/"): return self.send(200, {"streams": []})
        return self.send(404, {"message": "not found"})
    def do_POST(self):
        LOG.write("POST %s\n" % self.path); LOG.flush()
        p = urlparse(self.path).path
        if p == "/api/addonCollectionGet":
            return self.send(200, {"result": {"addons": [
                {"transportUrl": BASE + "/sss/manifest.json", "manifest": sss_manifest()},
                {"transportUrl": BASE + "/live/manifest.json", "manifest": live_manifest()}]
                + ([{"transportUrl": BASE + "/film/manifest.json", "manifest": film_manifest()}] if DETAIL else [])}})
        if p == "/api/datastoreGet": return self.send(200, {"result": []})
        return self.send(200, {"result": {}})

ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
