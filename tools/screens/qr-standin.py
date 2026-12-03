#!/usr/bin/env python3
"""A stand-in Jellyfin and Marquee server for tools/screens/tests/qr-signin.sh (debug builds only reach it).

  qr-standin.py PORT LOG

Jellyfin: public info, Quick Connect (code 123456, approved once POST /test/approve {"on": true}), sign-in by password
(home / right-pass), the user's libraries and one recently added film. Marquee server: /server.json with scrub on.
Every request is logged as "METHOD PATH [token]" ([token] = the Token in its Authorization header).
"""
import json, re, sys, threading
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

port, logpath = int(sys.argv[1]), sys.argv[2]
lock = threading.Lock()
approve = [False]
USER = {"Id": "user-1", "Name": "home"}


class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def send(self, code, body=None):
        b = json.dumps(body if body is not None else {}).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def note(self):
        t = re.search(r'Token="([^"]*)"', self.headers.get("Authorization", ""))
        with lock, open(logpath, "a") as f:
            f.write("%s %s %s\n" % (self.command, self.path, t.group(1) if t else "-"))

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        try: return json.loads(self.rfile.read(n) or b"{}")
        except Exception: return {}

    def do_GET(self):
        self.note()
        u = urlparse(self.path)
        q = {k.lower(): v for k, v in parse_qs(u.query).items()}
        if u.path == "/server.json":
            return self.send(200, {"api": 1, "name": "marquee-server", "version": "0.0.0", "features": {"scrub": True}})
        if u.path == "/System/Info/Public":
            return self.send(200, {"ProductName": "Jellyfin Server", "ServerName": "Stand-in", "Id": "srv-1", "Version": "12.4.0"})
        if u.path == "/QuickConnect/Connect":
            if q.get("secret", [""])[0] != "sec-1": return self.send(404)
            return self.send(200, {"Code": "123456", "Secret": "sec-1", "Authenticated": approve[0]})
        if u.path == "/Users/user-1/Views":
            return self.send(200, {"Items": [{"Id": "lib-m", "Name": "Movies", "CollectionType": "movies"},
                                             {"Id": "lib-s", "Name": "Shows", "CollectionType": "tvshows"}]})
        if u.path == "/Users/user-1/Items":
            if "Movie" not in q.get("includeitemtypes", [""])[0]: return self.send(200, {"Items": []})
            return self.send(200, {"Items": [{"Id": "m1", "Name": "Stand-in Film", "Type": "Movie", "ProductionYear": 2024,
                                              "ProviderIds": {"Imdb": "tt0111161"}, "ImageTags": {"Primary": "p1"}}]})
        return self.send(404)

    def do_POST(self):
        self.note()
        u = urlparse(self.path)
        b = self.body()
        if u.path == "/test/approve":
            approve[0] = bool(b.get("on"))
            return self.send(200, {"approve": approve[0]})
        if u.path == "/QuickConnect/Initiate":
            return self.send(200, {"Code": "123456", "Secret": "sec-1", "Authenticated": False})
        if u.path == "/Users/AuthenticateWithQuickConnect":
            if b.get("Secret") != "sec-1" or not approve[0]: return self.send(404)
            return self.send(200, {"AccessToken": "tok-qc", "User": USER})
        if u.path == "/Users/AuthenticateByName":
            if b.get("Username") == "home" and b.get("Pw") == "right-pass": return self.send(200, {"AccessToken": "tok-pw", "User": USER})
            return self.send(401)
        return self.send(404)


ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever()
