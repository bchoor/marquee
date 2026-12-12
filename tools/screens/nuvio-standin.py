#!/usr/bin/env python3
"""A stand-in Nuvio backend for tools/screens/tests/nuvio-account.sh (debug builds only reach it).

  nuvio-standin.py PORT LOG

Serves what Marquee calls: the discovery file, TV code sign-in (approved on a poll once /test/approve is on), email sign-in
(test@example.com / right-pass), token refresh, the account's profiles (Ann, Bea, Kids; Kids PIN 1234),
PIN checks, the sync owner, each profile's add-ons and those add-ons' manifests, each profile's media servers and
TV settings blob (kept as pushed; GET /test/sync shows them). Also a stand-in Stremio API (/api/...):
the account's add-ons (Gamma) and an empty library. Tokens last 1 s, so a
restarted app must refresh. Every request is logged as "METHOD PATH" (grant type included).

POST /test/hub {"on": true} (tools/screens/tests/home-hub.sh): profile 1 gains "Stand-in Streaming" (catalogs
Netflix movies and shows, HBO Max movies, Popular movies), the Stremio library has a title part-way and one on My List,
a stand-in Jellyfin answers under /jf, a Marquee server under / serves the "hulu" extension's Up next, and the profiles'
My Lists (sync_*_library: profile 2 has one film) are kept; /test/library shows them and every library call. Each profile
has watch progress (sync_pull_watch_progress), and Stand-in Cinemeta answers title details.
"""
import json, sys, threading, time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

port, logpath = int(sys.argv[1]), sys.argv[2]
BASE = "http://10.0.2.2:%d" % port
lock = threading.Lock()
polls = [0]
approve = [False]  # POST /test/approve {"on": true}: the TV code is approved on its next poll (else it stays pending)
stremio_profiles = [False]  # POST /test/stremio-profiles {"on": true}: the Stremio account has five profiles
STREMIO_PROFILES = [("own1", "Dad"), ("p2", "Mom"), ("p3", "Teen"), ("p4", "Little"), ("p5", "Guest")]
slow = [False]  # POST /test/slow {"on": true}: add-on manifests answer after 3 s (the loading screen holds for a screenshot)
PROFILES = [
    {"profile_index": 1, "name": "Ann", "avatar_color_hex": "#1E88E5", "avatar_url": BASE + "/img/ann.png", "uses_primary_addons": False},
    {"profile_index": 2, "name": "Bea", "avatar_color_hex": "#E53935", "avatar_id": "cat-1", "uses_primary_addons": False},
    {"profile_index": 3, "name": "Kids", "avatar_color_hex": "#43A047", "uses_primary_addons": True},
]
START = [dict(p) for p in PROFILES]
pushed = []
hub = [False]
LIB = {1: [{"content_id": "tt0167260", "content_type": "movie", "name": "Profile A List Film", "poster": BASE + "/img/p.png", "added_at": 2}],
       2: [{"content_id": "tt0120737", "content_type": "movie", "name": "Profile B List Film", "poster": BASE + "/img/p.png", "added_at": 1}]}
libcalls = []
CATALOGS = [("movie", "nfx", "Netflix"), ("series", "nfx", "Netflix"), ("movie", "hbm", "HBO Max"), ("movie", "pop", "Popular")]
# each profile's watch progress (sync_pull_watch_progress, ms): profile 1 part-way through a show and a film, done with a film
# (past 90%, so not Continue watching), profile 2 part-way through a film
PROGRESS = {
    1: [{"content_id": "tt0944947", "content_type": "series", "video_id": "tt0944947:2:3", "season": 2, "episode": 3, "position": 900000, "duration": 3600000, "last_watched": 1764800000000, "progress_key": "tt0944947_s2e3"},
        {"content_id": "tt0944947", "content_type": "series", "video_id": "tt0944947:1:1", "season": 1, "episode": 1, "position": 1200000, "duration": 3600000, "last_watched": 1764700000000, "progress_key": "tt0944947_s1e1"},
        {"content_id": "tt0816692", "content_type": "movie", "video_id": "tt0816692", "position": 9500000, "duration": 10000000, "last_watched": 1764750000000, "progress_key": "tt0816692"},
        {"content_id": "tt0110912", "content_type": "movie", "video_id": "tt0110912", "position": 2400000, "duration": 4800000, "last_watched": 1764600000000, "progress_key": "tt0110912"}],
    2: [{"content_id": "tt0114709", "content_type": "movie", "video_id": "tt0114709", "position": 1800000, "duration": 4800000, "last_watched": 1764800000000, "progress_key": "tt0114709"}],
}
META = {"tt0944947": "Nuvio Progress Show", "tt0110912": "Profile A Progress Film", "tt0816692": "Nuvio Finished Film", "tt0114709": "Profile B Progress Film"}
IDS = {"movie/nfx": "tt1000001", "series/nfx": "tt1000002", "movie/hbm": "tt1000003", "movie/pop": "tt1000004"}
SERVERS = {}  # profile index -> servers_json as last pushed (sync_push_media_servers)
BLOBS = {}  # profile index -> settings_json as last pushed (sync_push_profile_settings_blob, platform tv)
ADDONS = {
    1: [("cinemeta", "Stand-in Cinemeta", 0, True), ("alpha", "Alpha", 1, True), ("off", "Switched off", 2, False)],
    2: [("beta", "Beta", 0, True), ("cinemeta", "Stand-in Cinemeta", 1, True)],
}
PNG = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c4944415408d763f8ffff3f0005fe02fea7d6a4c60000000049454e44ae426082")


def session(email="test@example.com"):
    return {"access_token": "acc", "refresh_token": "ref", "token_type": "bearer", "expires_in": 1, "user": {"email": email}}


class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def send(self, code, body=None, ctype="application/json"):
        b = body if isinstance(body, bytes) else json.dumps(body if body is not None else {}).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def note(self):
        with lock, open(logpath, "a") as f:
            f.write("%s %s\n" % (self.command, self.path))

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        try: return json.loads(self.rfile.read(n) or b"{}")
        except Exception: return {}

    def do_GET(self):
        self.note()
        u = urlparse(self.path)
        q = parse_qs(u.query)
        if u.path == "/.well-known/nuvio":
            return self.send(200, {"self_hosted": True, "backend_url": BASE, "publishable_key": "anon",
                                   "capabilities": {"email_password_auth": True, "tv_login": True}})
        if u.path.startswith("/img/"): return self.send(200, PNG, "image/png")
        if u.path == "/jf/Users/u1/Items":
            series = "Series" in q.get("IncludeItemTypes", [""])[0]
            it = {"Id": "j2" if series else "j1", "Name": "JF Show" if series else "JF Movie", "Type": "Series" if series else "Movie",
                  "ProviderIds": {"Imdb": "tt0108778" if series else "tt0076759"}, "ImageTags": {"Primary": "x"}}
            return self.send(200, {"Items": [it]})
        if u.path == "/extensions/hulu/stremio/manifest.json":
            return self.send(200, {"id": "marquee.extension.hulu", "name": "Hulu", "version": "1.0.0", "resources": ["catalog"], "types": ["series"],
                                   "catalogs": [{"type": "series", "id": "upnext", "name": "Up next"}]})
        if u.path == "/extensions/hulu/stremio/catalog/series/upnext.json":
            return self.send(200, {"metas": [{"id": "hulu:show1", "type": "series", "name": "Hulu Show", "poster": BASE + "/img/p.png"}]})
        if u.path.startswith("/addon/streaming/catalog/"):
            t, c = u.path.split("/")[4], u.path.split("/")[5].replace(".json", "")
            name = {(a, b): n for a, b, n in CATALOGS}.get((t, c), c)
            return self.send(200, {"metas": [{"id": IDS.get(t + "/" + c, "tt1999999"), "type": t, "name": "%s %s title" % (name, t), "poster": BASE + "/img/p.png"}]})
        if u.path == "/test/sync": return self.send(200, {"servers": SERVERS, "blobs": BLOBS})
        if u.path == "/rest/v1/addons":
            pid = int(q.get("profile_id", ["eq.1"])[0].split(".")[1])
            rows = [{"url": "%s/addon/%s/manifest.json" % (BASE, i), "name": n, "sort_order": o, "enabled": e} for i, n, o, e in ADDONS.get(pid, [])]
            return self.send(200, sorted(rows, key=lambda r: r["sort_order"]))
        if u.path.startswith("/addon/cinemeta/meta/"):
            t, i = u.path.split("/")[4], u.path.split("/")[5].replace(".json", "")
            return self.send(200, {"meta": {"id": i, "type": t, "name": META.get(i, "Title " + i), "poster": BASE + "/img/p.png"}})
        if u.path.startswith("/addon/"):
            if slow[0]: time.sleep(3)
            i = u.path.split("/")[2]
            name = {a[0]: a[1] for v in ADDONS.values() for a in v}.get(i, i)
            cats = [{"type": t, "id": c, "name": n} for t, c, n in CATALOGS] if i == "streaming" else []
            return self.send(200, {"id": "standin." + i, "name": name, "version": "1.0.0", "resources": ["catalog", "stream"] if cats else ["meta", "stream"] if i == "cinemeta" else ["stream"], "types": ["movie", "series"], "catalogs": cats})
        return self.send(404, {"message": "not found"})

    def do_POST(self):
        self.note()
        u = urlparse(self.path)
        b = self.body()
        if u.path == "/api/addonCollectionGet":
            m = {"id": "standin.gamma", "name": "Gamma", "version": "1.0.0", "resources": ["stream"], "types": ["movie", "series"], "catalogs": []}
            return self.send(200, {"result": {"addons": [{"transportUrl": BASE + "/addon/gamma/manifest.json", "manifest": m}]}})
        if u.path == "/api/getUser":  # a Stremio account with several profiles, once POST /test/stremio-profiles {"on": true}
            if not stremio_profiles[0]: return self.send(200, {"result": {"_id": "own1"}})
            return self.send(200, {"result": {"_id": "own1", "premiumPrefs": {"userProfiles": {i: {"name": n, "hasPin": False} for i, n in STREMIO_PROFILES}}}})
        if u.path == "/api/premiumPrefs/getProfilesAddons":
            def one(n):
                m = {"id": "standin.gamma", "name": n + " add-on", "version": "1.0.0", "resources": ["stream"], "types": ["movie", "series"], "catalogs": []}
                return {"addons": [{"transportUrl": BASE + "/addon/gamma/manifest.json", "manifest": m}]}
            return self.send(200, {"result": {"profiles": {i: one(n) for i, n in STREMIO_PROFILES}}})
        if u.path == "/api/premiumPrefs/authenticateProfile":
            return self.send(200, {"result": {"authKey": "key-" + str(b.get("profileId"))}})
        if u.path == "/test/stremio-profiles":
            stremio_profiles[0] = bool(b.get("on"))
            return self.send(200, {"on": stremio_profiles[0]})
        if u.path == "/api/datastoreGet":
            if not hub[0]: return self.send(200, {"result": []})
            st = {"timeOffset": 600000, "duration": 3000000, "lastWatched": "2026-12-01T10:00:00.000Z", "video_id": "tt0903747:1:2"}
            return self.send(200, {"result": [
                {"_id": "tt0903747", "type": "series", "name": "Breaking Bad", "poster": "", "removed": False, "temp": True, "_mtime": "2026-12-01T10:00:00.000Z", "state": st},
                {"_id": "tt0133093", "type": "movie", "name": "Stremio List Film", "poster": "", "removed": False, "temp": False, "_mtime": "2026-11-30T10:00:00.000Z", "state": {"timeOffset": 0}}]})
        if u.path == "/test/hub":
            hub[0] = bool(b.get("on"))
            if hub[0] and ("streaming", "Stand-in Streaming", 2, True) not in ADDONS[1]: ADDONS[1].append(("streaming", "Stand-in Streaming", 2, True))
            return self.send(200, {"hub": hub[0]})
        if u.path == "/test/library": return self.send(200, {"lib": LIB, "calls": libcalls})
        if u.path == "/test/slow":
            slow[0] = bool(b.get("on"))
            return self.send(200, {"slow": slow[0]})
        if u.path == "/test/profiles":  # what the TV last sent to sync_push_profiles; {"reset": true} puts the three back
            if b.get("reset"): PROFILES[:] = [dict(p) for p in START]; pushed[:] = []
            return self.send(200, {"pushed": pushed})
        if u.path == "/test/approve":
            approve[0] = bool(b.get("on"))
            return self.send(200, {"approve": approve[0]})
        if u.path == "/auth/v1/token":
            grant = parse_qs(u.query).get("grant_type", [""])[0]
            if grant == "password":
                if b.get("email") == "test@example.com" and b.get("password") == "right-pass": return self.send(200, session())
                return self.send(400, {"error": "invalid_grant", "error_description": "Invalid login credentials"})
            if grant == "refresh_token":
                return self.send(200, session()) if b.get("refresh_token") == "ref" else self.send(400, {"error": "invalid_grant"})
        if u.path == "/rest/v1/rpc/start_device_login_session":
            polls[0] = 0
            return self.send(200, [{"device_code": "dev-123", "user_code": "WXYZ-7890", "verification_uri": BASE + "/link",
                                    "verification_uri_complete": BASE + "/link?code=WXYZ-7890", "expires_at": "2099-01-01T00:00:00+00:00", "poll_interval_seconds": 2}])
        if u.path == "/rest/v1/rpc/poll_tv_login_session":
            polls[0] += 1
            return self.send(200, [{"status": "approved" if approve[0] and polls[0] >= 2 else "pending"}])
        if u.path == "/functions/v1/tv-logins-exchange":
            return self.send(200, session()) if b.get("code") == "dev-123" else self.send(400, {"message": "bad code"})
        auth = self.headers.get("Authorization", "")
        if u.path.startswith("/rest/v1/rpc/") and auth != "Bearer acc":
            return self.send(401, {"message": "JWT expired"})
        rpc = u.path.rsplit("/", 1)[-1]
        if rpc == "sync_pull_profiles": return self.send(200, PROFILES)
        if rpc == "sync_push_profiles":
            pushed[:] = b.get("p_profiles") or []
            PROFILES[:] = [dict(p) for p in pushed]
            return self.send(200, None)
        if rpc == "sync_pull_media_servers":
            i = b.get("p_profile_id")
            return self.send(200, [{"servers_json": SERVERS[i], "updated_at": "2026-12-03T00:00:00+00:00"}] if i in SERVERS else [])
        if rpc == "sync_push_media_servers":
            SERVERS[b.get("p_profile_id")] = b.get("p_servers") or []
            return self.send(200, None)
        if rpc == "sync_pull_profile_settings_blob":
            i = b.get("p_profile_id")
            return self.send(200, [{"profile_id": i, "settings_json": BLOBS[i]}] if i in BLOBS and b.get("p_platform") == "tv" else [])
        if rpc == "sync_push_profile_settings_blob":
            BLOBS[b.get("p_profile_id")] = b.get("p_settings_json") or {}
            return self.send(200, None)
        if u.path == "/test/sync":  # {"blob": {...}}: the first profile's TV settings as Nuvio's own app left them
            if "blob" in b: BLOBS[1] = b["blob"]
            return self.send(200, {"servers": SERVERS, "blobs": BLOBS})
        if rpc == "sync_pull_profile_locks": return self.send(200, [{"profile_index": 3, "pin_enabled": True}])
        if rpc == "get_avatar_catalog": return self.send(200, [{"id": "cat-1", "display_name": "Cat", "storage_path": BASE + "/img/cat.png", "category": "x"}])
        if rpc == "get_sync_owner": return self.send(200, "owner-1")
        if rpc == "sync_pull_library":
            p, off, lim = b.get("p_profile_id"), b.get("p_offset", 0), b.get("p_limit", 200)
            libcalls.append("pull %s" % p)
            return self.send(200, LIB.get(p, [])[off:off + lim])
        if rpc == "sync_pull_watch_progress":
            if not hub[0]: return self.send(200, [])
            return self.send(200, [dict(r, user_id="owner-1", profile_id=b.get("p_profile_id")) for r in PROGRESS.get(b.get("p_profile_id"), [])])
        if rpc == "sync_push_watch_progress":
            for e in b.get("p_entries") or []:
                libcalls.append("progress %s %s %s/%s" % (b.get("p_profile_id"), e.get("progress_key"), e.get("position"), e.get("duration")))
            return self.send(200, None)
        if rpc == "sync_delete_watch_progress":
            for k in b.get("p_keys") or []: libcalls.append("progress-delete %s %s" % (b.get("p_profile_id"), k))
            return self.send(200, None)
        if rpc == "sync_push_library_items":
            p = b.get("p_profile_id")
            for it in b.get("p_items") or []:
                LIB.setdefault(p, [])
                LIB[p] = [x for x in LIB[p] if x["content_id"] != it["content_id"]] + [it]
                libcalls.append("push %s %s %s" % (p, it["content_id"], b.get("p_origin_client_id", "")[:8]))
            return self.send(200, None)
        if rpc == "sync_delete_library_items":
            p = b.get("p_profile_id")
            for k in b.get("p_keys") or []:
                LIB[p] = [x for x in LIB.get(p, []) if x["content_id"] != k["content_id"]]
                libcalls.append("delete %s %s" % (p, k["content_id"]))
            return self.send(200, None)
        if rpc == "verify_profile_pin":
            ok = b.get("p_profile_id") == 3 and b.get("p_pin") == "1234"
            return self.send(200, [{"unlocked": ok, "retry_after_seconds": 0}])
        return self.send(404, {"message": "could not find the function"})


ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever()
