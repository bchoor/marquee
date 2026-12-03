#!/usr/bin/env bash
# Watch state kept in SQLite (Bikram, 2026-12-03: "SQLite for all of them"), the agreed checks, under 60 s.
# Stand-ins only: a Trakt API (18300) from tools/screens/trakt-standin.py and add-ons serving a 160 s test film on 8096.
# Read from the app database (databases/marquee.db through tools/screens/store.py), the settings file and the debug log
# tags MarqueeStore, MarqueeTrakt, MarqueeWatchNext, MarqueeStats.
#  S2 an older build's settings (spots of two profiles, watched marks, Trakt queue, Continue card, dead source) are in
#     the database after the first start with the same values, and the old settings are gone
#  S3 a moved spot resumes at its seeded ms; an episode played resumes where it was left
#  S1 while a video plays 15 s, every 5 s save writes one spot row on the marquee-store thread, none on main
#  S10 Stats for nerds open: memory and CPU are read on the marquee-stats thread
#  S6 the TV's Continue row holds the episode at the spot the database holds
#  S4 Trakt sends made while Trakt is down are sent in order once it is up (after a restart)
#  S5 a dead source is still dead after a restart
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
TL="$WORK/trakt.log"; : > "$TL"
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=160 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -movflags +faststart "$WORK/test.mp4"
trakt() { python3 tools/screens/trakt-standin.py trakt 18300 "$TL" & TP=$!; }
trakt
cat > "$WORK/addons.py" <<'PY'
import sys
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
film = sys.argv[1]
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        if self.path.startswith("/test.mp4"):
            data = open(film, "rb").read()
            self.send_response(200); self.send_header("Content-Type", "video/mp4"); self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data); return
        self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers()
ThreadingHTTPServer(("0.0.0.0", 8096), H).serve_forever()
PY
python3 -I "$WORK/addons.py" "$WORK/test.mp4" & AP=$!
trap 'kill $TP $AP 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result.txt"; }
elog() { $A logcat -d -s MarqueeStore:I MarqueeTrakt:I MarqueeWatchNext:I MarqueeStats:I MarqueeExit:I | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
db() { $A exec-out run-as $PKG cat databases/marquee.db > "$WORK/marquee.db" 2>/dev/null; python3 -I tools/screens/store.py "$WORK/marquee.db" "$@"; }
prefs() { $A exec-out run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null; }
TRAKT=http://10.0.2.2:18300
NOW=$(( $(date +%s) * 1000 ))

# --- an older build's settings, as it left them
python3 -I - "$NOW" > "$WORK/marquee.xml" <<'PY'
import sys, json
from xml.sax.saxutils import escape, quoteattr
now = int(sys.argv[1])
s = lambda k, v: f"<string name={quoteattr(k)}>{escape(v)}</string>"
st = lambda k, v: f"<set name={quoteattr(k)}>" + "".join(f"<string>{escape(x)}</string>" for x in v) + "</set>"
print("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>")
print(s("watch_spots", json.dumps({"tt0111161": {"p": 0.25, "ms": 1000000, "d": 4000000, "at": now - 9000}})))
print(s("watch_spots:living-room", json.dumps({"tt0903747:1:3": {"p": 0.4125, "ms": 33000, "d": 80000, "at": now - 5000}})))
print(st("watched_eps:living-room", ["tt0903747:1:4"]))
print(st("trakt_watched:living-room", ["tt0903747:1:5"]))
print(s("trakt_queue", json.dumps([{"profile": "living-room", "method": "POST", "path": "/sync/history", "body": {"movies": [{"ids": {"imdb": "tt0000001"}}]}}])))
print(s("watch_next", json.dumps({"tt0468569": {"p": 0, "v": "tt0468569"}})))
print(s("dead_sources", json.dumps({"standin.X": now - 60000})))
print('<boolean name="stats_overlay" value="true" />')
print("</map>")
PY
B64=$(base64 -w0 < "$WORK/marquee.xml")
$A shell am force-stop $PKG
$A shell "run-as $PKG sh -c 'rm -f databases/marquee.db databases/marquee.db-journal; mkdir -p shared_prefs && echo $B64 | base64 -d > shared_prefs/marquee.xml'"
$A logcat -c
$A shell am start -n $HOME_ACT --es testProfiles living-room --es testProfile living-room --es testResumeAt tt0903747:1:3 >/dev/null
echo "ready in $(( $(date +%s) - T0 )) s"

# S2: moved into the database, the old settings gone
if ! waitlog "migrated" 8; then res S2 0 "no 'migrated' line (build without the change)"; echo "total $(( $(date +%s) - T0 )) s"; exit $fail; fi
waitlog "resume " 6 >/dev/null
mig=$(elog | grep -o 'migrated .*' | head -1)
got=$(db sql "SELECT 'spot', profile, key, ms, d FROM spots UNION ALL SELECT 'mark', profile, kind, id, '' FROM marks UNION ALL SELECT 'card', title, program, video, '' FROM watch_next UNION ALL SELECT 'dead', key, at, '', '' FROM dead_sources" | LC_ALL=C sort | tr '\t\n' ' ;')
want="card tt0468569 0 tt0468569 ;dead standin.X $(( NOW - 60000 ))  ;mark living-room mine tt0903747:1:4 ;mark living-room trakt tt0903747:1:5 ;spot  tt0111161 1000000 4000000;spot living-room tt0903747:1:3 33000 80000;"
left=$(prefs | grep -cE 'name="(watch_spots|watched_eps|trakt_watched|trakt_queue|watch_next|dead_sources)')
echo "$mig"
[ "$got" = "$want" ] && [ "$left" = 0 ] && echo "$mig" | grep -q 'queue=1' && res S2 1 "all rows moved with their values, old settings gone ($mig)" \
  || res S2 0 "database '$got' want '$want'; old settings left $left; $mig"

# S3 (first half): the moved spot
r3=$(elog | grep -o 'resume .* tt0903747:1:3 ms=[0-9]*' | tail -1 | grep -o 'ms=[0-9]*' | cut -d= -f2)

# --- S1, S10, S6: signed in to the stand-in Trakt as Living room (the moved send goes out), E1 plays 15 s with
# Stats for nerds open, then Back (debug hooks run only when the app starts, so each step starts it afresh)
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testProfile living-room --es testTrakt $TRAKT --es testTraktId cid-test --es testTraktSecret sec-test \
  --ez testTraktSignIn true --es testPlay http://10.0.2.2:8096/test.mp4 --ei testEp 1 --el testFrom 61000 >/dev/null
sleep 18
$A shell input keyevent 4; waitlog "exit start" 1 || $A shell input keyevent 4
sleep 2
L=$(elog)
spotw=$(echo "$L" | grep -c 'write spot tt0903747:1:1 on marquee-store'); spotmain=$(echo "$L" | grep 'write ' | grep -vc 'on marquee-store')
waited=$(echo "$L" | grep -c 'main waited')
[ "$spotw" -ge 3 ] && [ "$spotmain" = 0 ] && [ "$waited" = 0 ] && res S1 1 "$spotw spot writes, all on marquee-store; none on another thread; main never waited for the store" \
  || res S1 0 "spot writes on marquee-store $spotw, writes elsewhere $spotmain, main waited $waited"
stats=$(echo "$L" | grep -o 'memory and CPU read on [A-Za-z0-9_-]*' | sort | uniq -c | tr '\n' ';')
echo "$stats" | grep -q 'on marquee-stats' && ! echo "$stats" | grep -q 'on main' && res S10 1 "$stats" || res S10 0 "stats reads: '$stats'"
read sms sd <<< "$(db spot living-room tt0903747:1:1)"
row=$(echo "$L" | grep -o 'CONTINUE tt0903747:1:1 [0-9]*' | tail -1 | awk '{print $3}')
[ -n "$row" ] && [ "$sms" -gt 61000 ] && [ "$row" = "$sms" ] && res S6 1 "Continue card at $row ms = database spot $sms ms" || res S6 0 "Continue card '${row:-none}', database spot $sms"

# --- S4: Trakt down, three sends made (watched, watchlist, rating); back up, after a restart they go in order
kill $TP 2>/dev/null; wait $TP 2>/dev/null; : > "$TL"
$A shell am force-stop $PKG
$A shell am start -n $HOME_ACT --es testProfile living-room --ez testMark true >/dev/null
sleep 2
qd=$(db sql "SELECT count(*) FROM trakt_queue")
# what is waiting, oldest first, as Trakt will be sent it
want4=$(db sql "SELECT job FROM trakt_queue ORDER BY n" | python3 -I -c 'import sys, json; print("".join(json.loads(l)["method"] + " " + json.loads(l)["path"] + ";" for l in sys.stdin if l.strip()))')
trakt; sleep 0.5
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testProfile living-room --es testResumeAt tt0903747:1:1 >/dev/null
waitlog "resume " 8 >/dev/null; sleep 2
echo "--- Trakt stand-in got:"; cat "$TL"; echo "--- app sent:"; elog | grep -E 'sent row|queue (add|done)'; echo "---"
sent=$(grep -E '^(POST|DELETE) /(sync|scrobble)/' "$TL" | awk '{print $1" "$2}' | tr '\n' ';')
[ "${qd:-0}" -ge 2 ] && [ -n "$want4" ] && [ "$sent" = "$want4" ] && echo "$want4" | grep -q "/sync/ratings;$" && res S4 1 "$qd waiting while Trakt was down ($want4), sent in that order after the restart" \
  || res S4 0 "waiting while down: $qd ($want4); sent after restart: '$sent'"

# S3 (second half) and S5, after the restart
r1=$(elog | grep -o 'resume .* tt0903747:1:1 ms=[0-9]*' | tail -1 | grep -o 'ms=[0-9]*' | cut -d= -f2)
[ "${r3:-0}" = 33000 ] && [ -n "$r1" ] && [ "$r1" = "$sms" ] && res S3 1 "moved spot resumes at $r3 ms; E1 resumes at $r1 ms where it was left" \
  || res S3 0 "moved spot resumes at '${r3:-?}' (want 33000); E1 at '${r1:-?}', left at $sms"
dead=$(db dead 'standin\.X'); ld=$(elog | grep -o 'loaded .*dead [0-9]*' | tail -1)
[ "$dead" = 1 ] && echo "$ld" | grep -q 'dead 1' && res S5 1 "standin.X still dead after the restart ($ld)" || res S5 0 "dead rows $dead; '$ld'"

echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
