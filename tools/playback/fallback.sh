#!/usr/bin/env bash
# The dead-source fallback checks (PR #113) on the emulator (debug build, run by .github/workflows/playback.yml:
# script "fallback.sh", or "fallback.sh 1 2" for only those criteria). The title page of Breaking Bad S1 E1 lists
# debug-only stand-in sources in a fixed play order (HomeActivity "testSources" + "testOrder", "testTitle"),
# served by fallback_server.py on the host (10.0.2.2 from the emulator), which counts the requests to each:
#   A 503 "No playable release found"   B 404   C 302 to Real-cachesvc's failed-file clip   D the 2 min film
#   E the film after 6 s   F the film (a second working row to pick)
#  1 A dead: one request to A (no retry), the Toast, B starts      5 re-opened title: A, B, C DOWN, below D
#  2 A, B, C dead: "pick one" Toast and the Sources panel on top    6 E (6 s slow) plays and is not marked dead
#  3 order A, D: D's first frame within 15 s of Play                7 B being tried: Sources, pick D, retries stop
#  4 Sources button over D: panel with the filter pill, a pick plays within 5 s of the same spot
# The Toasts are read from the screen when uiautomator shows them; when it does not, the MarqueeFallback log
# line made at the same place stands in, and the output says so. 5 reuses what 2 left in the dead list.
OUT=${OUT:-playback}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=com.bchoor.marquee
HOME_ACT=$PKG/com.notdxbi.dxbi.tv.marquee.HomeActivity
HERE=$(dirname "$0")
WORK=$(mktemp -d)
mkdir -p "$OUT"
WANT=" ${*:-1 2 3 4 5 6 7 8} "
ffmpeg -loglevel error -f lavfi -i testsrc=size=640x360:rate=25:duration=120 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -movflags +faststart "$WORK/test.mp4"
head -c 65536 "$WORK/test.mp4" > "$WORK/failed.mp4"
python3 -I "$HERE/fallback_server.py" "$WORK" 8096 </dev/null >/dev/null 2>&1 &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
sleep 1
BASE=http://10.0.2.2:8096
T0=$(date +%s)
FAILS=0
log() { echo "$*" | tee -a "$OUT/result.txt"; }
pass() { log "PASS $1"; }
fail() { log "FAIL $1"; FAILS=$((FAILS+1)); }
want() { case "$WANT" in *" $1 "*) return 0;; *) return 1;; esac; }

flog() { $A logcat -d -v epoch MarqueeFallback:I '*:S' 2>/dev/null | tr -d '\r'; }
# waitlog PATTERN SECS: until the pattern is in the MarqueeFallback log
waitlog() { local i; for i in $(seq 1 $(( $2 * 2 ))); do flog | grep -q "$1" && return 0; sleep 0.5; done; return 1; }
# at PATTERN [N]: the epoch seconds of the Nth match (default the first)
at() { flog | grep "$1" | sed -n "${2:-1}p" | awk '{print $1}'; }
reqs() { grep -c "^$1\$" "$WORK/req.log" 2>/dev/null; true; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A pull /sdcard/u.xml "$1" >/dev/null 2>&1; }
top() { $A shell dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -1; }
focused() { $A shell dumpsys activity top | grep -E 'app:id/ctl_' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'ctl_[a-z]+' | head -1; }
# toast PATTERN SECS: the Toast text on screen (uiautomator does not always show a Toast: 1 when it did)
toast() { local end=$(( $(date +%s) + $2 )); while [ "$(date +%s)" -lt "$end" ]; do dump "$WORK/t.xml"; grep -q "$1" "$WORK/t.xml" 2>/dev/null && return 0; done; return 1; }
# begin ORDER play|open [reset]: a fresh app, the title page of S1 E1 with the stand-ins in that order
begin() {
  $A shell am force-stop $PKG; : > "$WORK/req.log"; $A logcat -c
  $A shell am start -n $HOME_ACT --es testSources "$BASE" --es testOrder "$1" --es testTitle "$2" ${3:+--ez testReset true} >/dev/null
}
# openpanel: the controls come up on a key press; Right walks to the Sources button (by focus), OK opens it
openpanel() {
  $A shell input keyevent 20; sleep 0.5
  local i f
  for i in $(seq 1 14); do
    f=$(focused)
    case "$f" in ctl_sources) break;; ctl_external|ctl_party) $A shell input keyevent 21;; *) $A shell input keyevent 22;; esac
    sleep 0.2
  done
  [ "$(focused)" = ctl_sources ] || return 1
  $A shell input keyevent 23; sleep 1.5
  top | grep -q SourcesOverlayActivity
}
# cards: the stand-in cards on screen, "D A! B! | D" (a ! after the letter: DOWN; after |: the focused card)
cards() { dump "$WORK/c.xml"; python3 -I "$HERE/cards.py" "$WORK/c.xml" 2>/dev/null; }
# pickrow LETTER: Down from the focused card to LETTER's card, then OK (by the order dumped, not a count)
pickrow() {
  local c order f i j n=-1 k=0
  for i in 1 2 3 4 5 6; do c=$(cards); [ -n "${c%% |*}" ] && break; sleep 1; done
  order=${c%% |*}; f=${c##*| }; echo "panel: $c" >> "$OUT/result.txt"
  [ "$f" = - ] && f=$(echo "$order" | cut -c1)
  for w in $order; do l=${w%!}; [ "$l" = "$f" ] && j=$k; [ "$l" = "$1" ] && n=$k; k=$((k+1)); done
  [ "$n" -ge 0 ] && [ -n "$j" ] || return 1
  for i in $(seq 1 $(( n - j ))); do $A shell input keyevent 20; sleep 0.3; done
  $A shell input keyevent 23
}

# 1: A answers 503 "No playable release found": no retry, the Toast, B starts
if want 1; then
  begin A,B,D play reset
  if toast "down, trying" 8; then seen="the Toast was read on screen"; else seen="Toast not readable by uiautomator, its log line was checked instead"; fi
  waitlog "first frame: Stand-in D" 12
  flog > "$OUT/c1.log"
  n=$(reqs A)
  if [ "$n" = 1 ] && flog | grep -q "next: Stand-in B .* after dead Stand-in A" && flog | grep -q "start: Stand-in B"; then
    pass "C1 A dead: one request to A (no retry), the Toast and B started ($seen)"
  else fail "C1 requests to A=$n; log: $(flog | grep -E 'dead|next|start' | sed 's/^[0-9.]* *[0-9]* *[0-9]* //' | tr '\n' ';')"; fi
fi

# 8: G answers like streammount did for Seinfeld S09E23-24 (503 "tried 3 release(s), none playable"): no retry, D plays
if want 8; then
  begin G,D play reset
  waitlog "first frame: Stand-in D" 15
  n=$(reqs G)
  if [ "$n" = 1 ] && flog | grep -q "next: Stand-in D .* after dead Stand-in G"; then pass "C8 streammount's Seinfeld answer: one request to G (no retry), D plays"
  else fail "C8 requests to G=$n; log: $(flog | grep -E 'dead|next|start' | sed 's/^[0-9.]* *[0-9]* *[0-9]* //' | tr '\n' ';')"; fi
  # the title opened again: G carries the DOWN chip and sorts below D
  begin G,D open
  for i in 1 2 3 4 5 6 7 8; do c=$(cards); case "$c" in *D*G*) break;; esac; sleep 1; done
  $A exec-out screencap -p > "$OUT/c8.png"
  if [ "${c%% |*}" = "D G!" ]; then pass "C8 re-opened: G shows DOWN and sorts below D ($c)"
  else fail "C8 re-opened: expected 'D G!', got '$c'"; fi
fi

# 2: A, B, C dead: after C the "pick one" Toast and the Sources panel on top
if want 2 || want 5; then
  begin A,B,C,D play reset
  if toast "pick one" 12; then seen="the Toast was read on screen"; else seen="Toast not readable by uiautomator, its log line was checked instead"; fi
  waitlog "gave up after 3 dead" 8
  sleep 1
  t=$(top); $A exec-out screencap -p > "$OUT/c2.png"
  if flog | grep -q "gave up after 3 dead" && echo "$t" | grep -q SourcesOverlayActivity; then
    pass "C2 A, B, C dead: 'pick one' and the Sources panel on top ($seen)"
  else fail "C2 top='$t'; log: $(flog | grep -E 'dead|gave|next|panel' | sed 's/^[0-9.]* *[0-9]* *[0-9]* //' | tr '\n' ';')"; fi
fi

# 5: the title opened again (what 2 left: A, B, C dead; D never failed)
if want 5; then
  begin A,B,C,D open
  for i in 1 2 3 4 5 6 7 8; do c=$(cards); case "$c" in *D*A*B*C*) break;; esac; sleep 1; done
  echo "title: $c" >> "$OUT/result.txt"; $A exec-out screencap -p > "$OUT/c5.png"
  order=${c%% |*}
  if [ "$order" = "D A! B! C!" ]; then pass "C5 A, B, C show DOWN and sort below D ($c)"
  else fail "C5 expected 'D A! B! C!', got '$c'"; fi
fi

# 3 and 4: order A, D, F. D plays within 15 s of Play; the Sources button; a pick plays from the same spot
if want 3 || want 4; then
  begin A,D,F play reset
  waitlog "first frame: Stand-in D" 20
  t0=$(at "start: Stand-in A"); t1=$(at "first frame: Stand-in D")
  d=$(python3 -I -c "import sys; print(round(float(sys.argv[2])-float(sys.argv[1]),1))" "${t0:-0}" "${t1:-0}" 2>/dev/null)
  if want 3; then
    if [ -n "$t0" ] && [ -n "$t1" ] && python3 -I -c "import sys; sys.exit(0 if float(sys.argv[1]) < 15 else 1)" "$d"; then pass "C3 order A, D: D's first frame ${d}s after Play"
    else fail "C3 A start='$t0' D first frame='$t1'"; fi
  fi
  if want 4; then
    sleep 2
    if openpanel; then
      c=$(cards)
      if grep -q 'Any quality' "$WORK/c.xml"; then pill=1; else pill=0; fi
      $A exec-out screencap -p > "$OUT/c4.png"
      if pickrow F && waitlog "switched to Stand-in F" 8 && waitlog "first frame: Stand-in F" 10; then
        sleep 4
        p=$(flog | grep "pick from the panel" | tail -1 | sed 's/.*from \([0-9]*\) ms.*/\1/')
        f=$(flog | grep "first frame at" | tail -1 | sed 's/.*at \([0-9-]*\) ms.*/\1/')
        if [ "$pill" = 1 ] && [ -n "$p" ] && [ -n "$f" ] && [ "$(( f - p ))" -le 5000 ] && [ "$(( p - f ))" -le 5000 ] && [ "$(flog | grep -c 'first frame: Stand-in F')" -ge 1 ]; then
          pass "C4 Sources panel opened with the filter pill; F plays from ${f} ms, picked at ${p} ms"
        else fail "C4 pill=$pill picked at '${p}' ms, F first frame at '${f}' ms"; fi
      else fail "C4 the pick did not play F (panel: $c)"; fi
    else fail "C4 the Sources panel did not open (top: $(top))"; fi
  fi
fi

# 6: E answers after 6 s, then plays; it is not marked dead
if want 6; then
  begin E,F play reset
  waitlog "first frame: Stand-in E" 25
  sleep 1
  dead=$($A shell run-as $PKG cat shared_prefs/marquee.xml 2>/dev/null | grep 'dead_sources' | grep -c 'standin.E')
  if flog | grep -q "first frame: Stand-in E" && ! flog | grep -q "dead:" && [ "$dead" = 0 ]; then pass "C6 E played after its 6 s, not marked dead"
  else fail "C6 E first frame: $(flog | grep -c 'first frame: Stand-in E'), dead lines: $(flog | grep -c 'dead:'), in the dead list: $dead"; fi
fi

# 7: B (slow dead: 404 after 10 s) is being tried after A; Sources, pick D: the retries stop and D plays
if want 7; then
  echo 10 > "$WORK/slowb"
  begin A,B,D play reset
  if waitlog "next: Stand-in B" 12 && openpanel; then
    if pickrow D && waitlog "first frame: Stand-in D" 10; then
      sleep 4
      after=$(flog | sed -n '/switched to Stand-in D/,$p' | grep -cE 'next:|dead:|gave up')
      if [ "$after" = 0 ] && [ "$(reqs B)" = 1 ] && [ "$(flog | grep -c 'first frame: Stand-in D')" = 1 ]; then pass "C7 while B was tried, the pick of D stopped the retries and D plays"
      else fail "C7 retry lines after the pick: $after, requests to B: $(reqs B)"; fi
    else fail "C7 D did not play after the pick ($(flog | grep -E 'start|switched|panel' | sed 's/^[0-9.]* *[0-9]* *[0-9]* //' | tr '\n' ';'))"; fi
  else fail "C7 the Sources panel did not open while B was tried (top: $(top))"; fi
  rm -f "$WORK/slowb"
fi

flog > "$OUT/fallback.log"
log "test took $(( $(date +%s) - T0 )) s"
cat "$OUT/result.txt" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
[ "$FAILS" = 0 ]
