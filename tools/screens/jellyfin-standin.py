#!/usr/bin/env python3
"""Stand-in Jellyfin for tools/screens/tests/sports-library.sh (PR 344: a downloaded sports replay is a Jellyfin source).
The app is signed in to it by the debug-only "testJellyfin" extra (TestSeed: user "u1", token "tok"), so there is no
sign-in call. It answers what app/src/main/java/dev/icaruslab/marquee/marquee/Emby.kt asks:
  GET /Users/u1/Items?SearchTerm=...   items whose name contains the term (case ignored), Jellyfin-like:
                                       "Abu Dhabi Grand Prix - Race", an Episode whose Path is the download extension's file
                                       "/data/sports/Formula 1/Season 2026/Abu.mkv", with its MediaSources (1080p, mp4);
                                       "The Shawshank Redemption", a Movie with IMDb id tt0111161 (no Path field asked)
                                       SortBy=DateCreated (no SearchTerm): the Movies, newest first, for Home's Recently added row
                                       Any other query (no SearchTerm): no items
  GET /Users/u1/Items/{id}             that item with its MediaSources and Path
  GET /Videos/{id}/stream.mp4          the test mp4 (MP4 argument), with Range support
  anything else under /Users, /Shows   {"Items": []}; other paths 404
Every request is logged to LOGFILE as "GET path?query" with the ApiKey value replaced by "…"; stream requests also
log "STREAM id bytes" once served.
DEMO_DONE (a path; README clip, tools/demo): once that file exists (the downloads stand-in writes it when its download of
DEMO_FILM is done), "Tears of Steel" (tt2285752, a Movie) is in the library too.
Usage: jellyfin-standin.py PORT LOGFILE MP4"""
import json, os, re, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

PORT = int(sys.argv[1]); LOG = open(sys.argv[2], "a"); MP4 = sys.argv[3]
PATH = "/data/sports/Formula 1/Season 2026/Abu.mkv"


def media(item_id, name, path, size):
    return {"Id": "ms-" + item_id, "Name": name, "Path": path, "Container": "mp4", "Size": size, "Protocol": "File",
            "MediaStreams": [{"Type": "Video", "Codec": "h264", "Width": 1920, "Height": 1080, "VideoRange": "SDR", "DisplayTitle": "1080p H264 SDR"},
                             {"Type": "Audio", "Codec": "aac", "DisplayTitle": "English - AAC - Stereo", "IsDefault": True, "Language": "eng"}]}


ITEMS = {
    "jf-abu": {"Id": "jf-abu", "Name": "Abu Dhabi Grand Prix - Race", "Type": "Episode", "SeriesName": "Formula 1", "Path": PATH,
               "MediaSources": [media("jf-abu", "Abu Dhabi Grand Prix - Race", PATH, 6_100_000_000)]},
    "jf-shaw": {"Id": "jf-shaw", "Name": "The Shawshank Redemption", "Type": "Movie", "ProviderIds": {"Imdb": "tt0111161"},
                "Path": "/data/movies/The Shawshank Redemption (1994)/Shawshank.mkv",
                "MediaSources": [media("jf-shaw", "The Shawshank Redemption", "/data/movies/The Shawshank Redemption (1994)/Shawshank.mkv", 9_400_000_000)]},
}

DEMO_DONE = os.environ.get("DEMO_DONE", "")
DEMO_ITEM = {"Id": "jf-tos", "Name": "Tears of Steel", "Type": "Movie", "ProductionYear": 2012, "ProviderIds": {"Imdb": "tt2285752"},
             "Path": "/data/movies/Tears of Steel (2012)/Tears.of.Steel.2012.1080p.mkv",
             "MediaSources": [media("jf-tos", "Tears of Steel", "/data/movies/Tears of Steel (2012)/Tears.of.Steel.2012.1080p.mkv", 9_000_000_000)]}


def items():
    return dict(ITEMS, **({"jf-tos": DEMO_ITEM} if DEMO_DONE and os.path.exists(DEMO_DONE) else {}))


def listed(it, fields):
    """An item as a search lists it: MediaSources and Path only when Fields asks for them, as Jellyfin does"""
    o = {k: v for k, v in it.items() if k not in ("MediaSources", "Path")}
    if "MediaSources" in fields: o["MediaSources"] = it["MediaSources"]
    if "Path" in fields: o["Path"] = it["Path"]
    return o


class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def send(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
        self.end_headers(); self.wfile.write(b)

    def video(self, item_id):
        size = os.path.getsize(MP4); start, end = 0, size - 1
        m = re.match(r"bytes=(\d*)-(\d*)", self.headers.get("Range") or "")
        if m:
            if m.group(1): start = int(m.group(1))
            if m.group(2): end = min(int(m.group(2)), size - 1)
        self.send_response(206 if m else 200)
        self.send_header("Content-Type", "video/mp4"); self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        if m: self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
        self.end_headers()
        sent = 0
        try:
            with open(MP4, "rb") as f:
                f.seek(start); left = end - start + 1
                while left > 0:
                    chunk = f.read(min(65536, left))
                    if not chunk: break
                    self.wfile.write(chunk); sent += len(chunk); left -= len(chunk)
        except (BrokenPipeError, ConnectionResetError):
            pass
        LOG.write("STREAM %s %d\n" % (item_id, sent)); LOG.flush()

    def do_GET(self):
        u = urlparse(self.path); p = u.path; q = parse_qs(u.query)
        LOG.write("GET %s\n" % re.sub(r"(ApiKey|api_key)=[^&]*", r"\1=…", self.path)); LOG.flush()
        m = re.match(r"^/Videos/([^/]+)/stream\.mp4$", p)
        if m: return self.video(m.group(1))
        if p == "/Users/u1/Items":
            term = q.get("SearchTerm", [""])[0].strip().lower()
            kinds = q.get("IncludeItemTypes", [""])[0].split(",")
            fields = q.get("Fields", [""])[0].split(",")
            newest = not term and q.get("SortBy", [""])[0] == "DateCreated"
            hits = [dict(listed(it, fields), ImageTags={"Primary": "p"}) if newest else listed(it, fields) for it in items().values()
                    if it["Type"] in kinds and (term in it["Name"].lower() if term else newest)]
            return self.send(200, {"Items": hits, "TotalRecordCount": len(hits)})
        m = re.match(r"^/Users/u1/Items/([^/]+)$", p)
        if m:
            it = items().get(m.group(1))
            return self.send(200, it) if it else self.send(404, {"message": "not found"})
        if p.startswith("/Users/") or p.startswith("/Shows/"): return self.send(200, {"Items": [], "TotalRecordCount": 0})
        return self.send(404, {"message": "not found"})


ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
