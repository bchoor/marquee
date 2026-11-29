# A stand-in Marquee server for tools/playback/playback.sh: takes every POST, notes its path and body, answers 200
import http.server
import sys

log = open(sys.argv[1], 'a')


class H(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        n = int(self.headers.get('Content-Length') or 0)
        log.write(self.path + ' ' + self.rfile.read(n).decode() + '\n')
        log.flush()
        self.send_response(200)
        self.send_header('Content-Length', '2')
        self.end_headers()
        self.wfile.write(b'{}')

    def do_GET(self):
        self.send_response(404)
        self.send_header('Content-Length', '0')
        self.end_headers()

    def log_message(self, *a):
        pass


http.server.ThreadingHTTPServer(('0.0.0.0', 8097), H).serve_forever()
