#!/usr/bin/env bash
# Leaving the player (Bikram, 2026-12-03: "exiting out of the player is very glitchy"), the agreed checks, under 60 s.
# Stand-ins only: a Trakt API (18300) and a Marquee server (18200) from tools/screens/trakt-standin.py, and stand-in
# add-ons with the test film on 8096 (debug hook testAddons). Read from the stand-ins' request logs and the debug log
# tags MarqueeExit (exit start / player stopped / keep / home drawn), Marquee (MainWatch "main busy"), MarqueeFallback.
#  C1 Back from a playing episode: the exit's own work, pause and stop each under 16 ms on the main thread,
#     and the longest main-thread message from Back to Home drawn below the 182 ms measured on main
#  C2 the player is stopped before anything is kept (log order)
#  C3 one close per exit: one /scrobble/stop and no /scrobble/pause after Back, one server spot, one library put
#  C4 every keep step runs on the marquee-close thread
#  C5 the episode resumes at the spot it was left (within 2 s of the server's spot, past where it started)
#  C6 Next: an episode that ends plays the next one (its first frame)
# Prints PASS/FAIL per check, plus the measured times (Back to Home drawn, longest main-thread message).
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
WORK=$(mktemp -d)
mkdir -p "$OUT"
T0=$(date +%s)
TL="$WORK/trakt.log"; SL="$WORK/server.log"; : > "$TL"; : > "$SL"
# an 80 s test film of about 2 MB+ (the player treats a file under 1 MB as a dead source)
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=80 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -movflags +faststart "$WORK/test.mp4"
python3 tools/screens/trakt-standin.py trakt 18300 "$TL" & TP=$!
python3 tools/screens/trakt-standin.py server 18200 "$SL" & SP=$!
# stand-in add-ons: any stream request answers with the test film, which is served from here too
cat > "$WORK/addons.py" <<'PY'
import sys, json, os
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
film = sys.argv[1]
class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        if "/stream/" in self.path:
            b = json.dumps({"streams": [{"url": "http://10.0.2.2:8096/test.mp4", "name": "Test 1080p", "title": "test.1080p.mp4"}]}).encode()
            self.send_response(200); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b); return
        if self.path.startswith("/test.mp4"):
            data = open(film, "rb").read()
            self.send_response(200); self.send_header("Content-Type", "video/mp4"); self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data); return
        self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers()
ThreadingHTTPServer(("0.0.0.0", 8096), H).serve_forever()
PY
python3 -I "$WORK/addons.py" "$WORK/test.mp4" & AP=$!
trap 'kill $TP $SP $AP 2>/dev/null' EXIT
fail=0
res() { local r; if [ "$2" = 1 ]; then r="PASS $1: $3"; else r="FAIL $1: $3"; fail=1; fi; echo "$r" | tee -a "$OUT/result.txt"; }
elog() { $A logcat -d -s MarqueeExit:D Marquee:D MarqueeFallback:D MarqueeWatchNext:D MarqueeTrakt:D | grep -v '^-'; }
waitlog() { local until=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$until" ]; do elog | grep -q -- "$1" && return 0; sleep 0.3; done; return 1; }
TRAKT=http://10.0.2.2:18300
FILM=http://10.0.2.2:8096/test.mp4
sleep 0.5
echo "ready in $(( $(date +%s) - T0 )) s"

# --- one play: Living room signs in to the stand-in Trakt, S1 E1 plays from 1:01
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --ez testNewTv true --es testServer http://10.0.2.2:18200 --es testTrakt $TRAKT --es testTraktId cid-test \
  --es testTraktSecret sec-test --es testProfiles living-room --es testProfile living-room --ez testTraktSignIn true --ez testAddons true \
  --es testPlay "$FILM" --ei testEp 1 --el testFrom 61000 >/dev/null
waitlog "first frame:" 15 >/dev/null
# signed in and Trakt told it is playing, then a few seconds of play
until=$(( $(date +%s) + 8 )); while [ "$(date +%s)" -lt "$until" ] && ! grep -q '^POST /scrobble/start' "$TL"; do sleep 0.3; done
sleep 3
: > "$TL"; : > "$SL"; $A logcat -c
$A shell input keyevent 4
# a Back just after the controls hid by themselves is forgiven once: a second Back leaves
waitlog "exit start" 1 || $A shell input keyevent 4
waitlog "home drawn" 4 >/dev/null; sleep 3
L=$(elog); echo "$L" > "$OUT/exit.log"
t0=$(echo "$L" | grep -m1 -o 'exit start at [0-9]*' | awk '{print $4}')
th=$(echo "$L" | grep -o 'home drawn at [0-9]*' | awk -v t="${t0:-0}" '$4 >= t {print $4; exit}')
# MainWatch: "main busy <ms> ms at <end uptime>"; a message ending after Back started at most <ms> before its end
busy() { echo "$L" | grep -o 'main busy [0-9]* ms at [0-9]*' | awk -v a="$1" -v b="$2" '$6 >= a && $6 <= b {print $3}' | sort -n | tail -1; }
# what ran on the main thread from Back to 3 s after, in the job log (the artifact can't always be downloaded)
echo "--- exit log ---"; echo "$L" | grep -E 'MarqueeExit|main busy' | grep -v 'main busy.*at [0-9]*$' | sed 's/^[0-9-]* //' | head -40
echo "$L" | grep -E 'main busy' | awk -v a="${t0:-0}" -v b=$(( ${t0:-0} + 3000 )) '{ for (i = 1; i <= NF; i++) if ($i == "at") { t = $(i + 1); sub(":", "", t); if (t + 0 >= a && t + 0 <= b) print; break } }' | cut -c1-400
echo "--- end ---"
toHome=$(busy "${t0:-0}" "${th:-0}"); after3=$(busy "${t0:-0}" $(( ${t0:-0} + 3000 )))
echo "measured: Back to Home drawn $(( ${th:-0} - ${t0:-0} )) ms; longest main-thread message Back to Home ${toHome:-none over 16} ms, in the 3 s after Back ${after3:-none over 16} ms" | tee -a "$OUT/result.txt"
ms() { echo "$L" | grep -o "exit $1 [0-9]* ms" | tail -1 | awk '{print $3}'; }
ew=$(ms work); ep=$(ms pause); es=$(ms stop); ef=$(echo "$L" | grep -o 'then finish() [0-9]* ms' | tail -1 | awk '{print $3}')
echo "Marquee's own exit work ${ew:-?} ms, then Android's finish() ${ef:-?} ms" | tee -a "$OUT/result.txt"
[ -n "$t0" ] && [ -n "$th" ] && [ -n "$ew" ] && [ -n "$ep" ] && [ -n "$es" ] && [ "$ew" -lt 16 ] && [ "$ep" -lt 16 ] && [ "$es" -lt 16 ] \
  && [ "${toHome:-0}" -lt 182 ] && res C1 1 "exit work $ew ms, pause $ep ms, stop $es ms; longest message Back to Home ${toHome:-under 16} ms (main 182)" \
  || res C1 0 "exit start '$t0', home drawn '$th', exit work '$ew', pause '$ep', stop '$es' ms, longest message ${toHome:-?} ms"

ls=$(echo "$L" | grep -n 'player stopped' | head -1 | cut -d: -f1); lk=$(echo "$L" | grep -n 'keep ' | head -1 | cut -d: -f1)
[ -n "$ls" ] && [ -n "$lk" ] && [ "$ls" -lt "$lk" ] && res C2 1 "player stopped (log line $ls) before the first keep (line $lk)" || res C2 0 "player stopped line '$ls', first keep line '$lk'"

stops=$(grep -c '^POST /scrobble/stop' "$TL"); pauses=$(grep -c '^POST /scrobble/pause' "$TL"); beats=$(grep -c '^POST /spots' "$SL")
puts=$(echo "$L" | grep -c 'library put')
[ "$stops" = 1 ] && [ "$pauses" = 0 ] && [ "$beats" = 1 ] && [ "$puts" = 1 ] && res C3 1 "1 stop, 0 pause, 1 server spot, 1 library put" \
  || res C3 0 "stops $stops, pauses $pauses, server spots $beats, library puts $puts; Trakt got: $(tr '\n' ';' < "$TL")"

keeps=$(echo "$L" | grep -o 'keep [a-z]* on [A-Za-z0-9_-]*'); kn=$(echo "$keeps" | grep -c .); off=$(echo "$keeps" | grep -vc 'on marquee-close$')
[ "$kn" -ge 2 ] && [ "$off" = 0 ] && res C4 1 "$(echo "$keeps" | tr '\n' ';')" || res C4 0 "keep lines: '$(echo "$keeps" | tr '\n' ';')'"

# C5 and C6 check the change breaks nothing: the build without it (Test workflow "before") stops here
if ! echo "$L" | grep -q 'player stopped'; then echo "total $(( $(date +%s) - T0 )) s (build without the change: C5, C6 not run)" | tee -a "$OUT/result.txt"; exit $fail; fi

# --- C5: the spot the server holds, and where a reopened app resumes
sv=$(curl -s http://127.0.0.1:18200/test/state | python3 -I -c "import sys, json; s = json.load(sys.stdin)['spots'].get('living-room', {}).get('tt0903747:1:1'); print(s['ms'] if s else 0)" 2>/dev/null)
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testProfile living-room --es testResumeAt tt0903747:1:1 >/dev/null
waitlog "resume " 6 >/dev/null; r=$(elog | grep -o 'resume .* ms=[0-9]*' | tail -1 | grep -o 'ms=[0-9]*' | cut -d= -f2)
[ -n "$r" ] && [ "${sv:-0}" -gt 61000 ] && [ $(( r > sv ? r - sv : sv - r )) -le 2000 ] && res C5 1 "resumes at $(( r / 1000 )) s, left at $(( sv / 1000 )) s" || res C5 0 "resume '$r', server spot '$sv'"

# --- C6: S1 E1 from 1:15 of 1:20 ends and S1 E2 plays
$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --es testProfile living-room --ez testAddons true --es testPlay "$FILM" --ei testEp 1 --el testFrom 75000 --ez testNext true >/dev/null
waitlog "play tt0903747:1:2" 20 >/dev/null
n=""; until=$(( $(date +%s) + 12 )); while [ "$(date +%s)" -lt "$until" ]; do n=$(elog | sed -n '/play tt0903747:1:2/,$p' | grep -m1 'first frame'); [ -n "$n" ] && break; sleep 0.5; done
[ -n "$n" ] && res C6 1 "S1 E2 started and drew its first frame ($(echo "$n" | sed 's/.*: //'))" || res C6 0 "$(elog | grep -E 'play tt|first frame|No sources|stopped' | tr '\n' ';')"

echo "total $(( $(date +%s) - T0 )) s" | tee -a "$OUT/result.txt"
exit $fail
