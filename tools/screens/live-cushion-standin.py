#!/usr/bin/env python3
"""Stand-in live HLS server for tools/screens/tests/live-cushion.sh (Bikram, 2026-12-06: smooth live TV on spiky lines).
A live channel made of the 2 s segments in MEDIA_DIR/h/s<N>.ts: the playlist slides with the clock (the newest segment
is the one "airing" now), keeps the last 40 segments (80 s), and has no end tag.
- /c1.m3u8: with EXT-X-PROGRAM-DATE-TIME (clock times: Media3's own live speed control works)
- /c2.m3u8: without (most IPTV playlists: Media3 knows no live offset, Marquee's own control works)
- /c3.m3u8, /c4.m3u8: same as c1 (the app's test playlist has four channels)
- /playlist.m3u, /logo.png: the app's channel list and logo
A gap (the line giving nothing): while MEDIA_DIR/gap holds a time (epoch seconds) in the future, every request waits
until then before it is answered. Every request is logged with the time it was answered.
Usage: live-cushion-standin.py PORT LOGFILE MEDIA_DIR"""
import os, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(sys.argv[1]); LOG = open(sys.argv[2], "a"); MEDIA = os.path.abspath(sys.argv[3])
BASE = "http://10.0.2.2:%d" % PORT
SEG = 2; WINDOW = 40
COUNT = len([f for f in os.listdir(os.path.join(MEDIA, "h")) if f.endswith(".ts")])
T0 = time.time()

def gap_until():
    try:
        with open(os.path.join(MEDIA, "gap")) as f: return float(f.read().strip() or 0)
    except (OSError, ValueError): return 0.0

def media_playlist(clock):
    # starts with a full window, so a channel opens like a real one
    newest = min(WINDOW + int((time.time() - T0) / SEG), COUNT)
    first = max(0, newest - WINDOW)
    lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:%d" % SEG, "#EXT-X-MEDIA-SEQUENCE:%d" % first]
    for i in range(first, newest):
        if clock:
            at = T0 + (i - WINDOW) * SEG
            lines.append("#EXT-X-PROGRAM-DATE-TIME:" + time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(at)) + ".%03dZ" % int((at % 1) * 1000))
        lines += ["#EXTINF:%d.0," % SEG, "h/s%d.ts" % i]
    return "\n".join(lines) + "\n"

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_GET(self):
        while time.time() < gap_until(): time.sleep(0.1)
        p = self.path.split("?")[0]
        kind = "application/octet-stream"
        if p in ("/c1.m3u8", "/c2.m3u8", "/c3.m3u8", "/c4.m3u8"):
            body = media_playlist(p != "/c2.m3u8").encode(); kind = "application/vnd.apple.mpegurl"
        elif p == "/playlist.m3u":
            body = ("#EXTM3U\n" + "".join('#EXTINF:-1 tvg-id="c%d" tvg-logo="%s/logo.png" group-title="US News",Channel %d\n%s/c%d.m3u8\n' % (n, BASE, n, BASE, n) for n in range(1, 5))).encode()
        else:
            path = os.path.normpath(os.path.join(MEDIA, p.lstrip("/")))
            if not path.startswith(MEDIA + os.sep) or not os.path.isfile(path):
                self.send_error(404); return
            with open(path, "rb") as f: body = f.read()
            if p.endswith(".ts"): kind = "video/mp2t"
        self.send_response(200)
        self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(body))); self.end_headers()
        self.wfile.write(body)
        LOG.write("%.1f %s\n" % (time.time(), p)); LOG.flush()

ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
