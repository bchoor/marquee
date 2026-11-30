# Stand-in sources for tools/playback/fallback.sh. Usage: fallback_server.py WORKDIR PORT
# WORKDIR holds test.mp4 (a working film) and failed.mp4 (a small file). Every request to /s/<name> is noted as one
# line "<name>" in WORKDIR/req.log, so the test can count retries.
#   A  503 {"error":{"message":"No playable release found"}}   G  503 "tried 3 release(s), none playable" (streammount, Seinfeld)      B  404 (after WORKDIR/slowb seconds, when that file exists)
#   C  302 to /videos/failed_infringement_v2.mp4 (Real-cachesvc's failed-file clip)
#   D, F  the working film      E  the working film, the first request answered after 6 s
#   H  500 with an empty body (not streammount)      I  200, then the connection is reset before any data
#   J  a short, small film (WORKDIR/short.mp4) at an ordinary path      K  1.5 MB of random bytes as video/mp4
#   L  200 and its headers, then no data at all      M  the film: the first request gets its first 200 KB and is reset
#   3 s after; every later request is reset at once (an error after the first picture)
import http.server
import os
import socket
import struct
import sys
import time

work, port = sys.argv[1], int(sys.argv[2])
slow_e = [True]
m_last = [0.0]


class H(http.server.BaseHTTPRequestHandler):
    def note(self, name):
        with open(os.path.join(work, 'req.log'), 'a') as f:
            f.write(name + '\n')

    def reset(self):
        # RST instead of a clean close: SO_LINGER with a zero timeout
        try:
            self.wfile.flush()
            self.connection.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack('ii', 1, 0))
            self.connection.close()
        except OSError:
            pass
        self.close_connection = True

    def film(self, path, limit=None):
        size = os.path.getsize(path)
        a, b, code = 0, size - 1, 200
        r = self.headers.get('Range')
        if r and r.startswith('bytes='):
            lo, _, hi = r[6:].partition('-')
            a = int(lo or 0)
            b = int(hi) if hi else size - 1
            b = min(b, size - 1)
            code = 206
        self.send_response(code)
        self.send_header('Content-Type', 'video/mp4')
        self.send_header('Accept-Ranges', 'bytes')
        self.send_header('Content-Length', str(b - a + 1))
        if code == 206:
            self.send_header('Content-Range', 'bytes %d-%d/%d' % (a, b, size))
        self.end_headers()
        with open(path, 'rb') as f:
            f.seek(a)
            left = b - a + 1 if limit is None else min(limit, b - a + 1)
            while left > 0:
                d = f.read(min(65536, left))
                if not d:
                    break
                self.wfile.write(d)
                left -= len(d)

    def do_GET(self):
        try:
            p = self.path.split('?')[0]
            if p.startswith('/s/'):
                n = p[3:]
                self.note(n)
                if n in ('A', 'G'):
                    # G: streammount's real answer for Seinfeld S09E23-24 on 2026-11-30 (all 3 releases taken down)
                    body = b'{"error":{"message":"No playable release found"}}' if n == 'A' else b'{"error":{"message":"tried 3 release(s), none playable"}}'
                    self.send_response(503)
                    self.send_header('Content-Type', 'application/json')
                    self.send_header('Content-Length', str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                elif n == 'B':
                    slow = os.path.join(work, 'slowb')
                    if os.path.exists(slow):
                        time.sleep(float(open(slow).read().strip() or 0))
                    self.send_response(404)
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                elif n == 'H':
                    self.send_response(500)
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                elif n == 'I':
                    self.send_response(200)
                    self.send_header('Content-Type', 'video/mp4')
                    self.send_header('Content-Length', '3000000')
                    self.end_headers()
                    self.reset()
                elif n == 'J':
                    self.film(os.path.join(work, 'short.mp4'))
                elif n == 'K':
                    body = os.urandom(1500000)
                    self.send_response(200)
                    self.send_header('Content-Type', 'video/mp4')
                    self.send_header('Content-Length', str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                elif n == 'L':
                    self.send_response(200)
                    self.send_header('Content-Type', 'video/mp4')
                    self.send_header('Content-Length', '3000000')
                    self.end_headers()
                    self.wfile.flush()
                    time.sleep(40)
                elif n == 'M':
                    # the first request of a play, not a retry (those follow within seconds of each other)
                    first = time.time() - m_last[0] > 20
                    m_last[0] = time.time()
                    self.film(os.path.join(work, 'test.mp4'), limit=200000 if first else 0)
                    if first:
                        time.sleep(3)
                    self.reset()
                elif n == 'C':
                    self.send_response(302)
                    self.send_header('Location', '/videos/failed_infringement_v2.mp4')
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                else:
                    if n == 'E' and slow_e[0]:
                        slow_e[0] = False
                        time.sleep(6)
                    self.film(os.path.join(work, 'test.mp4'))
            elif p.startswith('/videos/'):
                self.film(os.path.join(work, 'failed.mp4'))
            else:
                self.send_response(404)
                self.send_header('Content-Length', '0')
                self.end_headers()
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, *a):
        pass


http.server.ThreadingHTTPServer(('0.0.0.0', port), H).serve_forever()
