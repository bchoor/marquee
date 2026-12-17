#!/usr/bin/env python3
"""Stand-ins for tools/screens/tests/trakt-app.sh and trakt-sync.sh (debug builds only reach them).

  trakt-standin.py trakt PORT LOG [MP4]   a Trakt API: device-code sign-in (account n for the n-th code, taken at
                                          once), token renewal (POST /test/token sets lifetime and answer), /users/settings with a picture, the five rows, playback and history
                                          per account, scrobbles; every request is logged as "METHOD PATH TOKEN"
  trakt-standin.py server PORT LOG        a Marquee server's /household, /dead-sources and /spots, as marquee-server keeps them
                                          (kept in LOG.state, so a restart keeps them; /test/state shows them, /test/dead plants marks)
"""
import json, sys, time, threading, zlib, struct
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

mode, port, logpath = sys.argv[1], int(sys.argv[2]), sys.argv[3]
mp4 = sys.argv[4] if len(sys.argv) > 4 else ""
pending = len(sys.argv) > 5 and sys.argv[5] == "pending"  # the device code is never approved (a sign-in dialog that stays open)
lock = threading.Lock()
codes = [0]
life = [7776000]   # seconds a new token lasts (POST /test/token)
renew = ["ok"]     # how /oauth/token answers (POST /test/token)
ends = {}          # access token -> when it runs out (a call with it after that gets 401, as Trakt answers)
next_account = [0]  # POST /test/next-account {"n": 1}: the next sign-in is that account again (another TV, same profile)
playback = {}   # token -> {id: (progress, paused_at)}
household = [None]
prefs = {}
dead = {}
spots = {}


def png():
    raw = b"\x00\xff\x80\x00" * 1
    def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def send(self, code, body=None, ctype="application/json"):
        b = body if isinstance(body, bytes) else json.dumps(body if body is not None else {}).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        try: return json.loads(self.rfile.read(n) or b"{}")
        except Exception: return {}

    def note(self, b):
        tok = (self.headers.get("Authorization") or "").replace("Bearer ", "") or "-"
        extra = f" progress={b['progress']}" if isinstance(b, dict) and "progress" in b else ""
        with lock, open(logpath, "a") as f: f.write(f"{self.command} {self.path} {tok}{extra}\n")
        return tok

    def do_GET(self): self.handle_any()
    def do_POST(self): self.handle_any()
    def do_PUT(self): self.handle_any()
    def do_DELETE(self): self.handle_any()

    def handle_any(self):
        u = urlparse(self.path)
        p = u.path
        b = self.body() if self.command in ("POST", "PUT") else {}
        tok = self.note(b)
        (self.trakt if mode == "trakt" else self.marquee)(p, parse_qs(u.query), tok, b)

    def trakt(self, p, q, tok, b):
        n = tok.replace("tok-", "")
        if p == "/test.mp4" and mp4:
            data = open(mp4, "rb").read()
            return self.send(200, data, "video/mp4")
        if p.startswith("/avatar-"): return self.send(200, png(), "image/png")
        if p == "/test/next-account":
            next_account[0] = int(b.get("n", 0)); return self.send(204, b"")
        if p == "/test/token":
            # {"life": seconds a new token lasts, "renew": "ok" | "refuse" (400, as Trakt for a spent refresh token) | "drop" (no answer)}
            life[0] = int(b.get("life", life[0])); renew[0] = b.get("renew", renew[0]); return self.send(204, b"")
        if p == "/oauth/token":
            if renew[0] == "drop": self.connection.close(); return
            if renew[0] == "refuse": return self.send(400, {"error": "invalid_grant"})
            with lock: codes[0] += 1; c = codes[0]
            ends[f"tok-{c}"] = time.time() + life[0]
            return self.send(200, {"access_token": f"tok-{c}", "refresh_token": f"ref-{c}", "expires_in": life[0], "created_at": int(time.time())})
        if tok in ends and time.time() > ends[tok]: return self.send(401, {"error": "invalid_token"})
        if p == "/oauth/device/code":
            with lock:
                if next_account[0]: c = next_account[0]; next_account[0] = 0
                else: codes[0] += 1; c = codes[0]
            return self.send(200, {"device_code": f"dev-{c}", "user_code": f"CODE{c}", "verification_url": "https://trakt.tv/activate", "interval": 1, "expires_in": 600})
        if p == "/oauth/device/token":
            if pending: return self.send(400, {"error": "authorization_pending"})
            c = str(b.get("code", "")).replace("dev-", "")
            ends[f"tok-{c}"] = time.time() + life[0]
            return self.send(200, {"access_token": f"tok-{c}", "refresh_token": f"ref-{c}", "expires_in": life[0], "created_at": int(time.time())})
        # a person's credits with every title's ids (Search's person rows, C8): the debug TMDB sample's three films
        if p.startswith("/people/") and p.endswith("/movies"):
            films = [(693134, "tt15239678", "Dune: Part Two"), (438631, "tt1160419", "Dune"), (872585, "tt15398776", "Oppenheimer")]
            return self.send(200, {"cast": [{"character": "", "movie": {"title": t, "ids": {"trakt": i, "slug": str(i), "imdb": tt, "tmdb": i}}} for i, tt, t in films], "crew": {}})
        if p.startswith("/people/") and p.endswith("/shows"):
            return self.send(200, {"cast": [], "crew": {}})
        if p == "/users/settings":
            return self.send(200, {"user": {"username": f"acct-{n}", "name": f"Account {n}", "images": {"avatar": {"full": f"http://10.0.2.2:{port}/avatar-{n}.png"}}}})
        mv = lambda t, i: {"title": t, "year": 2020, "ids": {"imdb": i}}
        rows = {
            "/sync/watchlist/movies": [{"movie": mv(f"Watchlist acct-{n}", "tt0111161")}],
            # the combined watchlist: one title saved outside Marquee (Kodi, say) and one the Nuvio list also has
            "/sync/watchlist": [{"type": "movie", "listed_at": "2026-12-01T00:00:00.000Z", "movie": mv(f"Watchlist acct-{n}", "tt0111161")},
                                {"type": "movie", "listed_at": "2026-11-30T00:00:00.000Z", "movie": mv("Both lists film", "tt0167260")}],
            "/recommendations/movies": [mv(f"Recommended acct-{n}", "tt0068646")],
            "/recommendations/shows": [mv(f"Recommended show acct-{n}", "tt0903747")],
            "/movies/trending": [{"watchers": 1, "movie": mv("Trending movie", "tt0468569")}],
            "/shows/trending": [{"watchers": 1, "show": mv("Trending show", "tt0944947")}],
        }
        if p in rows: return self.send(200, rows[p])
        if p == "/sync/playback/episodes":
            out = []
            for vid, (pr, at) in playback.get(tok, {}).items():
                tt, s, e = vid.split(":")
                out.append({"id": abs(hash(vid)) % 100000, "progress": pr, "paused_at": at, "show": {"ids": {"imdb": tt}}, "episode": {"season": int(s), "number": int(e)}})
            return self.send(200, out)
        if p.startswith("/scrobble/"):
            show, ep = b.get("show"), b.get("episode")
            if show and ep and p != "/scrobble/start":
                vid = f"{show['ids']['imdb']}:{ep['season']}:{ep['number']}"
                with lock: playback.setdefault(tok, {})[vid] = (b.get("progress", 0), time.strftime("%Y-%m-%dT%H:%M:%S.000Z", time.gmtime()))
            return self.send(201, {"action": p.split("/")[-1], "progress": b.get("progress")})
        if self.command == "GET": return self.send(200, [])
        return self.send(201, {})

    def marquee(self, p, q, tok, b):
        if p == "/server.json": return self.send(200, {"name": "marquee-server", "features": {"scrub": True}})
        if p == "/household":
            if self.command == "PUT":
                with lock:
                    held = household[0] or {}
                    if b.get("updatedAt", 0) < held.get("updatedAt", 0): return self.send(409, {})
                    household[0] = b
                return self.send(204, b"")
            return self.send(200, household[0]) if household[0] else self.send(404, {})
        if p == "/dead-sources":
            if self.command == "POST":
                with lock:
                    for k, m in (b.get("marks") or {}).items():
                        if k not in dead or dead[k]["at"] < m.get("at", 0): dead[k] = m
                return self.send(204, b"")
            # every mark, old ones too: the app itself must not show a mark over a week old (D3)
            return self.send(200, {"marks": dead})
        if p == "/test/dead":  # the test plants a mark (D3: one from 8 days ago)
            with lock: dead.update(b)
            return self.send(204, b"")
        if p == "/spots":
            prof = (q.get("profile") or [""])[0]
            if self.command == "POST":
                with lock:
                    m = spots.setdefault(prof, {})
                    if b.get("ms", 0) <= 0: [m.pop(k) for k in list(m) if m[k]["id"] == b.get("id")]
                    else: m[b["id"] + ("#" + b["cut"] if b.get("cut") else "")] = b
                return self.send(204, b"")
            return self.send(200, {"spots": sorted(spots.get(prof, {}).values(), key=lambda s: -s["at"])})
        if p == "/prefs":  # PUT /prefs?profile=: one key's change, kept as sent
            prof = (q.get("profile") or [""])[0]
            if self.command == "PUT":
                with lock: prefs.setdefault(prof, {})[b.get("key", "")] = b.get("value")
                return self.send(204, b"")
            return self.send(200, {"prefs": [{"profile": pr, "key": k, "value": v, "at": 0} for pr, kv in prefs.items() for k, v in kv.items()]})
        if p == "/test/state": return self.send(200, {"household": household[0], "dead": dead, "spots": spots, "prefs": prefs})
        return self.send(404, {})


# the server's state outlives a restart (a server that was down comes back with what it had), as marquee-server's files do
state = logpath + ".state"
if mode == "server":
    try:
        d = json.load(open(state)); household[0] = d["household"]; dead.update(d["dead"]); spots.update(d["spots"])
    except Exception: pass
    def keep():
        while True:
            time.sleep(0.3)
            with lock: json.dump({"household": household[0], "dead": dead, "spots": spots}, open(state, "w"))
    threading.Thread(target=keep, daemon=True).start()
ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever()
