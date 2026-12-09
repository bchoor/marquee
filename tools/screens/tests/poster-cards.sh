#!/usr/bin/env bash
# Poster cards (Bikram, 2026-11-30): one rating, one baseline, IN THEATERS. Three agreed checks, under 2 minutes.
# My List holds two films (debug hook testWatchlist). A stand-in on the runner answers as Cinemeta (year 2025,
# IMDb 7.8), as the Marquee server (/omdb: IMDb, RT and MC) and as its TMDB pass-through: "Film In Cinemas" opened
# in cinemas 10 days ago with no digital release; "Film Streaming" opened 60 days ago and went digital 20 days ago.
#  C1 under each poster: the year on the left and exactly one rating on the right, the IMDb one ("★ 7.8")
#  C2 the year and the rating share one baseline: their boxes have the same height and centre (within 1 px)
#  C3 "Film In Cinemas" has an IN THEATERS badge on its poster; "Film Streaming" has none
# Read from a uiautomator dump. Prints PASS/FAIL per check.
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
cat > "$WORK/standin.py" <<'PY'
import json, re, datetime, http.server
day = lambda n: (datetime.date.today() - datetime.timedelta(days=n)).isoformat()
FILMS = {"tt30144839": (1, day(10), [(3, day(10))]), "tt26581740": (2, day(60), [(3, day(60)), (4, day(20))])}
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        p = self.path.split("?")[0]; body = None
        m = re.match(r"^/cinemeta/meta/movie/(tt\d+)\.json$", p)
        if m and m.group(1) in FILMS: body = {"meta": {"id": m.group(1), "type": "movie", "name": "x", "releaseInfo": "2025", "imdbRating": "7.8"}}
        m = re.match(r"^/omdb/(tt\d+)\.json$", p)
        if m and m.group(1) in FILMS: body = {"imdb": "7.8", "rt": "92%", "mc": "80"}
        m = re.match(r"^/tmdb/3/find/(tt\d+)$", p)
        if m and m.group(1) in FILMS:
            f = FILMS[m.group(1)]; body = {"movie_results": [{"id": f[0], "release_date": f[1]}], "tv_results": []}
        m = re.match(r"^/tmdb/3/movie/(\d+)/release_dates$", p)
        if m:
            f = [v for v in FILMS.values() if v[0] == int(m.group(1))]
            if f: body = {"id": f[0][0], "results": [{"iso_3166_1": "US", "release_dates": [{"type": t, "release_date": d + "T00:00:00.000Z"} for t, d in f[0][2]]}]}
        b = json.dumps(body).encode() if body is not None else b"{}"
        self.send_response(200 if body is not None else 404); self.send_header("Content-Type", "application/json"); self.end_headers(); self.wfile.write(b)
http.server.ThreadingHTTPServer(("0.0.0.0", 8096), H).serve_forever()
PY
python3 "$WORK/standin.py" </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
T1=$(date +%s)
fail=0
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fail=1; fi | tee -a "$OUT/result.txt"; }

$A shell pm clear $PKG >/dev/null
$A shell am start -n $HOME_ACT --ez testAddons true --es testServer "http://10.0.2.2:8096" --ez testWatchlist true >/dev/null
sleep 12
$A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml > "$WORK/u.xml"
cp "$WORK/u.xml" "$OUT/poster-cards.xml"
$A exec-out screencap -p > "$OUT/poster-cards.png"

# per film: "year|rating|year box h,centre|rating box h,centre|badge" from the nodes under and on its poster
read_card() { python3 - "$WORK/u.xml" "$1" <<'PY'
import re, sys
x = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
nodes = []
for m in re.finditer(r'<node [^>]*>', x):
    n = m.group(0); b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if b: nodes.append((tuple(map(int, b.groups())), re.search(r' text="([^"]*)"', n).group(1), re.search(r'content-desc="([^"]*)"', n).group(1)))
card = next((b for b, t, d in nodes if d == sys.argv[2]), None)
if not card: print("no card"); sys.exit()
l, t, r, btm = card
under = sorted((b for b in nodes if b[1] and l - 4 <= b[0][0] and b[0][2] <= r + 4 and btm - 30 <= b[0][1] <= btm + 60), key=lambda n: n[0][0])
on = [n[1] for n in nodes if n[1] and l <= n[0][0] and n[0][2] <= r and t <= n[0][1] and n[0][3] <= btm]
geo = lambda b: "%d,%.1f" % (b[3] - b[1], (b[1] + b[3]) / 2)
y = under[0] if under else None; rt = under[-1] if len(under) > 1 else None
print("|".join([y[1] if y else "", rt[1] if rt else "", geo(y[0]) if y else "", geo(rt[0]) if rt else "", "IN THEATERS" if "IN THEATERS" in on else ""]))
PY
}
IN=$(read_card "Film In Cinemas"); OUTF=$(read_card "Film Streaming")
echo "Film In Cinemas: $IN"; echo "Film Streaming: $OUTF"
IFS='|' read -r y1 r1 g1 h1 b1 <<<"$IN"; IFS='|' read -r y2 r2 g2 h2 b2 <<<"$OUTF"

# C1
[ "$y1" = 2025 ] && [ "$r1" = "★ 7.8" ] && [ "$y2" = 2025 ] && [ "$r2" = "★ 7.8" ] && ok=1 || ok=0
res C1 $ok "under posters: '$y1' / '$r1' and '$y2' / '$r2'"
# C2
same() { python3 -c "import sys; a=list(map(float,'$1'.split(','))); b=list(map(float,'$2'.split(','))); sys.exit(0 if abs(a[0]-b[0])<=1 and abs(a[1]-b[1])<=1 else 1)" 2>/dev/null; }
same "$g1" "$h1" && same "$g2" "$h2" && ok=1 || ok=0
res C2 $ok "year box (h,centre) $g1 vs rating $h1; $g2 vs $h2"
# C3
[ "$b1" = "IN THEATERS" ] && [ -z "$b2" ] && ok=1 || ok=0
res C3 $ok "In Cinemas badge '$b1', Streaming badge '$b2'"

echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $fail
