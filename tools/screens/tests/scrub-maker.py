# Stand-ins for tools/screens/tests/scrub-maker.sh, both in this one process:
#  - the source of a film (port 8096): serves files from a folder with byte ranges, slowly (a wait before the
#    first byte, then a capped rate), and notes every connection opening and closing and every request
#  - a Marquee server (port 8097): keeps the scrub pictures (BIF) sent with PUT /scrub/<key>.bif, serves them
#    back on GET, answers 404 for a key it has none for, and notes every request. Part sets (/scrub/<key>.part.bif:
#    the pictures made so far) are kept apart, never served as the full set, and dropped when it arrives
# Usage: scrub-maker.py <folder with the films> <folder of BIFs it starts with> <log file>
# Several ranges in one request (bytes=a-b,c-d) are answered as multipart/byteranges. Options (environment):
#  SOURCE_SHARED=1     the rate is shared by all connections (the home line), not given to each
#  REFUSE_NAME, REFUSE_AFTER  bounded requests for that file after the REFUSE_AFTER-th are answered 429
#  WHOLE_NAME          several ranges asked of that file are answered with the whole file (200), as some hosts do
# The log is one JSON object a line: {"t": seconds, "what": ..., ...}.
import json
import os
import select
import socket
import socketserver
import sys
import threading
import time
import http.server

FILMS, BIFS, LOG = sys.argv[1], sys.argv[2], open(sys.argv[3], 'a')
FIRST_BYTE_S = 0.3
BYTES_PER_S = int(os.environ.get('SOURCE_BYTES_PER_S', 4 << 20))
# a test may change the source speed between plays by writing bytes per second to this file
RATE_FILE = os.environ.get('SOURCE_RATE_FILE', '')


SHARED = os.environ.get('SOURCE_SHARED') == '1'
REFUSE_NAME = os.environ.get('REFUSE_NAME', '')
WHOLE_NAME = os.environ.get('WHOLE_NAME', '')
REFUSE_AFTER = int(os.environ.get('REFUSE_AFTER', '0') or 0)
bounded_seen = {}
pace_lock = threading.Lock()
next_free = [0.0]


def pace(n):
    """Seconds to wait after sending n bytes: on its own connection, or in turn on the shared line"""
    if not SHARED:
        return n / rate()
    with pace_lock:
        now = time.time()
        start = max(now, next_free[0])
        next_free[0] = start + n / rate()
        return next_free[0] - now


def rate():
    try:
        return int(open(RATE_FILE).read().strip()) if RATE_FILE else BYTES_PER_S
    except (OSError, ValueError):
        return BYTES_PER_S
lock = threading.Lock()
open_now = 0
conn_ids = iter(range(1, 1 << 30))
bifs = {n[:-4]: open(os.path.join(BIFS, n), 'rb').read() for n in os.listdir(BIFS) if n.endswith('.bif')}


def note(**kw):
    with lock:
        LOG.write(json.dumps(dict(t=round(time.time(), 3), **kw)) + '\n')
        LOG.flush()


def gone(sock):
    """True when the other side has closed the connection"""
    r, _, _ = select.select([sock], [], [], 0)
    if not r:
        return False
    try:
        return sock.recv(1, socket.MSG_PEEK) == b''
    except OSError:
        return True


def wait(sock, seconds):
    """Waits, looking every 10 ms whether the other side closed; False when it did"""
    until = time.time() + seconds
    while True:
        if gone(sock):
            return False
        left = until - time.time()
        if left <= 0:
            return True
        time.sleep(min(0.01, left))


class Quiet(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *a):
        pass

    def answer(self, code, body=b'', headers=()):
        self.send_response(code)
        for k, v in headers:
            self.send_header(k, v)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class Source(Quiet):
    def setup(self):
        global open_now
        super().setup()
        with lock:
            open_now += 1
            self.conn, n = next(conn_ids), open_now
        note(what='open', conn=self.conn, open=n)

    def finish(self):
        global open_now
        with lock:
            open_now -= 1
            n = open_now
        note(what='close', conn=self.conn, open=n)
        try:
            super().finish()
        except OSError:
            pass

    def do_GET(self):
        path = os.path.join(FILMS, os.path.basename(self.path.split('?')[0]))
        if not os.path.isfile(path):
            return self.answer(404)
        size = os.path.getsize(path)
        name = os.path.basename(path)
        rng = self.headers.get('Range', '')
        ranges = []
        if rng.startswith('bytes='):
            for part in rng[6:].split(','):
                a, _, b = part.strip().partition('-')
                ranges.append((int(a or 0), min(int(b), size - 1) if b else size - 1))
        start, end = ranges[0] if ranges else (0, size - 1)
        if start >= size:
            return self.answer(416, headers=[('Content-Range', 'bytes */%d' % size)])
        bounded = bool(rng) and not rng.endswith('-')
        if bounded and name == REFUSE_NAME and REFUSE_AFTER:
            with lock:
                bounded_seen[name] = bounded_seen.get(name, 0) + 1
                n = bounded_seen[name]
            if n > REFUSE_AFTER:
                note(what='refused', conn=self.conn, file=name, n=n)
                return self.answer(429, b'{"error":"too many requests"}')
        note(what='get', conn=self.conn, file=name, start=start, bounded=bounded, length=sum(b - a + 1 for a, b in ranges) if ranges else size, ranges=max(1, len(ranges)))
        sock = self.connection
        sent = 0
        multi = None
        whole = len(ranges) > 1 and name == WHOLE_NAME
        if whole:
            rng, ranges, start, end = '', [], 0, size - 1
        if len(ranges) > 1:
            boundary = 'SCRUBTESTBOUNDARY'
            with open(path, 'rb') as f:
                body = b''
                for a, b in ranges:
                    f.seek(a)
                    body += ('--%s\r\nContent-Type: application/octet-stream\r\nContent-Range: bytes %d-%d/%d\r\n\r\n' % (boundary, a, b, size)).encode() + f.read(b - a + 1) + b'\r\n'
                multi = body + ('--%s--\r\n' % boundary).encode()
            start, end = 0, len(multi) - 1
        if wait(sock, FIRST_BYTE_S):
            self.send_response(206 if rng else 200)
            self.send_header('Accept-Ranges', 'bytes')
            if multi is not None:
                self.send_header('Content-Type', 'multipart/byteranges; boundary=SCRUBTESTBOUNDARY')
            elif rng:
                self.send_header('Content-Range', 'bytes %d-%d/%d' % (start, end, size))
            self.send_header('Content-Length', str(end - start + 1))
            if multi is None:
                self.send_header('Content-Type', 'application/octet-stream')
            self.end_headers()
            try:
                import io
                with (io.BytesIO(multi) if multi is not None else open(path, 'rb')) as f:
                    f.seek(start)
                    left = end - start + 1
                    while left > 0:
                        chunk = f.read(min(64 << 10, left))
                        if not chunk:
                            break
                        # (a full socket means the player has enough: wait for room, still watching for a close)
                        while True:
                            if gone(sock):
                                raise ConnectionResetError()
                            if select.select([], [sock], [], 0.01)[1]:
                                break
                        sock.sendall(chunk)
                        sent += len(chunk)
                        left -= len(chunk)
                        if sent % (4 << 20) < len(chunk):
                            note(what='sent', conn=self.conn, file=os.path.basename(path), sent=sent)
                        if not wait(sock, pace(len(chunk))):
                            raise ConnectionResetError()
            except OSError:
                self.close_connection = True
        else:
            self.close_connection = True
        note(what='done', conn=self.conn, start=start, sent=sent, whole=sent == end - start + 1, file=name, answered_whole=whole)


parts = {}


def spots(body):
    """(spots, spots with a picture) of a BIF: an empty entry is a spot without one"""
    n = int.from_bytes(body[12:16], 'little')
    offs = [int.from_bytes(body[64 + 8 * i + 4:64 + 8 * i + 8], 'little') for i in range(n + 1)]
    return n, sum(1 for i in range(n) if offs[i + 1] > offs[i])


class Marquee(Quiet):
    def key(self):
        p = self.path.split('?')[0]
        return p[len('/scrub/'):].removesuffix('.bif') if p.startswith('/scrub/') else None

    def do_GET(self):
        k = self.key()
        if k and k.endswith('.part'):
            # the pictures a client made so far, as marquee-server keeps them (never once the full set is in)
            k = k[:-5]
            b = parts.get(k) if k not in bifs else None
            note(what='server', method='GET', path=self.path.split('?')[0], part=True, found=b is not None, pictures=spots(b)[1] if b else 0)
            if b is None:
                return self.answer(404, b'{"error":"no part set"}')
            return self.answer(200, b, [('Content-Type', 'application/octet-stream')])
        b = bifs.get(k) if k else None
        note(what='server', method='GET', path=self.path.split('?')[0], has_url='url=' in self.path, make0='make=0' in self.path, found=b is not None)
        if b is None:
            return self.answer(404, b'{"error":"unknown file; send url"}')
        self.answer(200, b, [('X-Scrub-Final', '1'), ('Content-Type', 'application/octet-stream')])

    def do_PUT(self):
        body = self.rfile.read(int(self.headers.get('Content-Length') or 0))
        k = self.key()
        magic = body[:8] == b'\x89BIF\r\n\x1a\n'
        count = int.from_bytes(body[12:16], 'little') if magic else -1
        if k and k.endswith('.part'):
            k = k[:-5]
            n, have = spots(body) if magic else (-1, -1)
            note(what='server', method='PUT', path=self.path.split('?')[0], part=True, bytes=len(body), magic=magic, count=n, pictures=have)
            if magic and k not in bifs:
                parts[k] = body
            return self.answer(200 if magic else 400, b'{}')
        note(what='server', method='PUT', path=self.path.split('?')[0], bytes=len(body), magic=magic, count=count)
        if k and magic:
            bifs[k] = body
            parts.pop(k, None)
            if os.environ.get('SAVE_PUTS'):
                open(os.path.join(os.environ['SAVE_PUTS'], k + '.bif'), 'wb').write(body)
        self.answer(200 if k and magic else 400, b'{}')

    def do_DELETE(self):
        note(what='server', method='DELETE', path=self.path.split('?')[0])
        self.answer(200, b'{}')

    def do_POST(self):
        self.rfile.read(int(self.headers.get('Content-Length') or 0))
        self.answer(200, b'{}')


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


# (SOURCE_PORT / MARQUEE_PORT: other ports, when another stand-in holds these)
threading.Thread(target=Server(('0.0.0.0', int(os.environ.get('MARQUEE_PORT', 8097))), Marquee).serve_forever, daemon=True).start()
Server(('0.0.0.0', int(os.environ.get('SOURCE_PORT', 8096))), Source).serve_forever()
