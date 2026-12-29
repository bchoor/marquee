import http.server, pathlib, sys
class Fixture(http.server.BaseHTTPRequestHandler):
    def log_message(self,*args): pass
    def do_GET(self):
        name=self.path[1:]
        if name not in ('index.m3u8','index0.ts','index1.ts'):
            return self.send_error(404)
        data=pathlib.Path(name).read_bytes()
        self.send_response(200)
        self.send_header("Content-Type","video/mp2t" if name.endswith(".ts") else "application/vnd.apple.mpegurl")
        self.send_header("Content-Length",str(len(data)))
        self.end_headers()
        self.wfile.write(data)
with http.server.ThreadingHTTPServer(("127.0.0.1",0),Fixture) as server:
    pathlib.Path(sys.argv[1]).write_text(str(server.server_port))
    server.serve_forever()
