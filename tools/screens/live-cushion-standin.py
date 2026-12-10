#!/usr/bin/env python3
"""Stand-in live HLS server for tools/screens/tests/live-cushion.sh (Bikram, 2026-12-06: smooth live TV on spiky lines).
A live channel made of the 2 s segments in MEDIA_DIR/h/s<N>.ts: the playlist slides with the clock (the newest segment
is the one "airing" now), keeps the last 40 segments (80 s), and has no end tag.
- /c1.m3u8: with EXT-X-PROGRAM-DATE-TIME (clock times: Media3's own live speed control works)
- /c2.m3u8: without (most IPTV playlists: Media3 knows no live offset, Marquee's own control works)
- /c3.m3u8, /c4.m3u8: same as c1 (the app's test playlist has four channels)
- /playlist.m3u, /logo.png: the app's channel list and logo
A line speed (optional 4th argument, Mbps a second in turn, e.g. "15,15,15,2,0" spiky or "4" steady): segment bytes
are sent no faster than that, all connections together, the pattern repeating every len(pattern) seconds.
A gap (the line giving nothing): while MEDIA_DIR/gap holds a time (epoch seconds) in the future, every request waits
until then before it is answered (with a path prefix after the time, only that source's requests wait). Every request is logged with the time it was answered.
Sources for the source checks (tools/screens/tests/live-probe.sh), each its own address:
- /m/<height>-<lang>-<mbps>/index.m3u8: a multivariant playlist (RESOLUTION, BANDWIDTH, the sound's LANGUAGE), its
  live.m3u8 (with clock times) and segments from MEDIA_DIR/h<height> (720: MEDIA_DIR/h), each sent at <mbps> (0: as fast as it goes)
- /one/<...>: the same, on a host that allows one stream: the first source asked for owns it, any other gets 429
- MEDIA_DIR/playlist.m3u, when there, is the channel list served
- /vod.m3u8: every segment and an end (a rerun: not live)
- /s/m/..., /s/one/...: the /m/ and /one/ sources under /s/, where a title page's test sources live
- /f/<film>/<height>-<lang>-<mbps>/...: the same as /m/, from MEDIA_DIR/f/<film>/h<height> (the README's Live TV tour,
  one film a channel; tools/demo/prep.sh)
Usage: live-cushion-standin.py PORT LOGFILE MEDIA_DIR [MBPS_PATTERN]"""
import os, re, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(sys.argv[1]); LOG = open(sys.argv[2], "a"); MEDIA = os.path.abspath(sys.argv[3])
BASE = "http://10.0.2.2:%d" % PORT
SEG = 2; WINDOW = 40
COUNT = len([f for f in os.listdir(os.path.join(MEDIA, "h")) if f.endswith(".ts")])
T0 = time.time()
RATE = [float(x) for x in sys.argv[4].split(",")] if len(sys.argv) > 4 and sys.argv[4] else None
LOCK = threading.Lock(); SLOT = [0, 0]  # the current second, bytes sent in it

def send_paced(w, body):
    # 8 KB at a time, within the second's allowance (the whole server's), else wait for the next second
    i = 0
    while i < len(body):
        chunk = body[i:i + 8192]
        with LOCK:
            now = int(time.time())
            if SLOT[0] != now: SLOT[0], SLOT[1] = now, 0
            allow = RATE[now % len(RATE)] * 1e6 / 8
            ok = SLOT[1] + len(chunk) <= allow
            if ok: SLOT[1] += len(chunk)
        if ok:
            w.write(chunk); i += len(chunk)
        else:
            time.sleep(max(0.005, now + 1 - time.time()))

def send_at(w, body, mbps):
    # one connection held to mbps
    began = time.time(); i = 0
    while i < len(body):
        w.write(body[i:i + 8192]); i += 8192
        ahead = began + i * 8 / (mbps * 1e6) - time.time()
        if ahead > 0: time.sleep(ahead)

OWNER = [None]
SRC = re.compile(r"^/(m|one|f/\w+)/(\d+)-([a-z]{2,3})-(\d+)/(index\.m3u8|live\.m3u8|s(\d+)\.ts)$")
COUNTS = {}

def count_in(d):
    # segments in a source's folder (the film channels each have their own)
    if d not in COUNTS: COUNTS[d] = len([f for f in os.listdir(d) if f.endswith(".ts")]) if os.path.isdir(d) else 0
    return COUNTS[d]

def gap_until(p):
    # "TIME" holds every request; "TIME PREFIX" only those whose path starts with PREFIX (one source)
    try:
        with open(os.path.join(MEDIA, "gap")) as f: parts = f.read().split()
        if len(parts) > 1 and not p.startswith(parts[1]): return 0.0
        return float(parts[0]) if parts else 0.0
    except (OSError, ValueError): return 0.0

def media_playlist(clock, seg_dir="h/", count=None):
    # starts with a full window, so a channel opens like a real one; a film channel loops its segments
    count = COUNT if count is None else count
    newest = WINDOW + int((time.time() - T0) / SEG)
    if count == COUNT: newest = min(newest, COUNT)
    first = max(0, newest - WINDOW)
    lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:%d" % SEG, "#EXT-X-MEDIA-SEQUENCE:%d" % first]
    for i in range(first, newest):
        if clock:
            at = T0 + (i - WINDOW) * SEG
            lines.append("#EXT-X-PROGRAM-DATE-TIME:" + time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(at)) + ".%03dZ" % int((at % 1) * 1000))
        if count != COUNT and i > 0 and i % count == 0: lines.append("#EXT-X-DISCONTINUITY")
        lines += ["#EXTINF:%d.0," % SEG, "%ss%d.ts" % (seg_dir, i)]
    return "\n".join(lines) + "\n"

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def do_GET(self):
        p = self.path.split("?")[0]
        # /s/m/..., /s/one/...: the same sources, as a title page's test sources (TitleActivity testOrder: $base/s/<name>)
        if p.startswith("/s/m/") or p.startswith("/s/one/"): p = p[2:]
        while time.time() < gap_until(p): time.sleep(0.1)
        kind = "application/octet-stream"
        m = SRC.match(p); pace = 0
        if m:
            host, h, lang, mbps, leaf, n = m.group(1), int(m.group(2)), m.group(3), int(m.group(4)), m.group(5), m.group(6)
            spec = "%s-%s-%s" % (h, lang, mbps)
            if host == "one":
                with LOCK:
                    if OWNER[0] is None: OWNER[0] = spec
                    owner = OWNER[0]
                if spec != owner:
                    self.send_error(429)
                    LOG.write("%.1f %s 429 0\n" % (time.time(), p)); LOG.flush(); return
            if leaf == "index.m3u8":
                body = ("#EXTM3U\n#EXT-X-VERSION:3\n"
                        '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",LANGUAGE="%s",NAME="%s",DEFAULT=YES,AUTOSELECT=YES\n'
                        '#EXT-X-STREAM-INF:BANDWIDTH=8200000,RESOLUTION=%dx%d,AUDIO="a"\nlive.m3u8\n' % (lang, lang, h * 16 // 9, h)).encode()
                kind = "application/vnd.apple.mpegurl"
            elif leaf == "live.m3u8":
                film = host[2:] if host.startswith("f/") else None
                cnt = count_in(os.path.join(MEDIA, "f", film, "h%d" % h)) if film else None
                body = media_playlist(True, "", cnt).encode(); kind = "application/vnd.apple.mpegurl"
            else:
                if host.startswith("f/"):
                    d = os.path.join(MEDIA, "f", host[2:], "h%d" % h)
                    path = os.path.join(d, "s%d.ts" % (int(n) % max(1, count_in(d))))
                else:
                    path = os.path.join(MEDIA, "h" if h == 720 else "h%d" % h, "s%s.ts" % n)
                if not os.path.isfile(path): self.send_error(404); return
                with open(path, "rb") as f: body = f.read()
                kind = "video/mp2t"; pace = mbps
        elif p == "/vod.m3u8":
            lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:%d" % SEG, "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-MEDIA-SEQUENCE:0"]
            for i in range(COUNT): lines += ["#EXTINF:%d.0," % SEG, "h/s%d.ts" % i]
            body = ("\n".join(lines + ["#EXT-X-ENDLIST"]) + "\n").encode(); kind = "application/vnd.apple.mpegurl"
        elif p == "/playlist.m3u" and os.path.isfile(os.path.join(MEDIA, "playlist.m3u")):
            with open(os.path.join(MEDIA, "playlist.m3u"), "rb") as f: body = f.read()
        elif p in ("/c1.m3u8", "/c2.m3u8", "/c3.m3u8", "/c4.m3u8"):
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
        began = time.time()
        if pace: send_at(self.wfile, body, pace)
        elif RATE and p.endswith(".ts"): send_paced(self.wfile, body)
        else: self.wfile.write(body)
        # when it was answered, how long sending took, and its size (the checks work delivery out from these)
        LOG.write("%.1f %s %.3f %d\n" % (time.time(), p, time.time() - began, len(body))); LOG.flush()

ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
