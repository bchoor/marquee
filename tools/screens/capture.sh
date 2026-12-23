#!/usr/bin/env bash
# Drives Marquee on an emulator (or a TV: ADB_SERIAL=<tv-address>:5555) through steps.txt and saves,
# for every step, the screen as <n>-<name>.png and the view tree as <n>-<name>.xml in $OUT.
# A step line is:  name: KEY KEY ...   with keys LEFT RIGHT UP DOWN OK HOLD (long OK) BACK PLAY PAUSE MENU DEL (Backspace) ESC (hides the keyboard) ENTER (the keyboard search key) SEARCHKEY (the remote's Search key)
# WAIT<s> (sleep s seconds), READY:<text> (wait until a text on screen contains it, any case, every 0.5 s, fail after 15 s;
# use _ for a space) and TYPE:<text>. Lines starting with # are notes.
# PLAYSTATS plays tests/stats-film.mp4 (served from this machine) so the player and its stats can be opened.
# PLAYEP plays the same film as an episode ("S1 E1" on the line under the title).
# PROVIDERS opens the title page with the stand-in sources of tests/providers.sh.
# STATSBTN brings up the player controls and moves the remote to the stats button.
# TEXT:<words> / NOTEXT:<words> check that a text on screen contains / does not contain them (use _ for a space).
# TICKS logs the ticked (selected) chips once the step is done. FOCUS:<what> checks where the remote is once the step is done: FOCUS:poster (a poster card) or
# FOCUS:<words> (the focused view's text). A step whose check fails is listed and the walk exits 1.
# AT:<Activity>[/<focus>] waits (about 30 s) until that activity is on top and, if given, the focused view's text or content
# description is <focus> (use _ for a space; "poster" = any poster card). If it never is, the walk stops there.
# GUARD=1 (always on a signed-in account): no key is sent unless Marquee is on top, OK / HOLD / ENTER only right
# after a passed AT:, PLAY never. A refused key stops the walk.
# OPENSHOW opens Breaking Bad's page with S3 E1 finished (debug hook testWatched), so S3 E2 is up next.
# FOCUSHAS:<words> / FOCUSLACKS:<words>: the focused view's content description contains / does not contain them.
# OPENSERIES:<imdb id> opens that show's page. ORDER:a,b,c checks those texts sit left to right in that order. TOPIS:<words> waits (10 s) until the top
# activity line matches the grep pattern <words> (OK on a trailer opened the player). TOPROW checks the remote is on the top visible row of the list. EDGE checks the season chips fade out at the scroller's right edge (check.py).
# UPTO:<text> presses UP (at most 6) until the focused view's text is exactly <text>; it fails if it never is.
set -uo pipefail
OUT=${OUT:-screens}
STEPS=${1:-$(dirname "$0")/steps.txt}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
mkdir -p "$OUT"
stop() { $A exec-out screencap -p > "$OUT/stopped.png"; echo "STOPPED at $name: $*"; exit 3; }
top_activity() { $A shell dumpsys activity activities </dev/null | grep -m1 -E "topResumedActivity|mResumedActivity"; }
# guard <what is about to be sent>: with GUARD=1, refuse anything that could act on the wrong screen
guard() {
  [ -n "${GUARD:-}" ] || return 0
  case $1 in OK|HOLD|ENTER) [ -n "$at" ] || stop "$1 without a passed AT: just before it" ;; PLAY) stop "PLAY is not sent with GUARD=1" ;; esac
  local t; t=$(top_activity)   # a variable, not a pipe: under pipefail an early grep exit would read as "not on top"
  case $t in *" dev.icaruslab.marquee"*) ;; *) stop "$1 not sent, Marquee is not on top: $t" ;; esac
}
# at_screen <Activity>[/<focus>]
at_screen() {
  local act=${1%%/*} focus="" i f="" t=""
  case $1 in */*) focus=${1#*/}; focus=${focus//_/ } ;; esac
  for i in $(seq 1 30); do
    t=$(top_activity)
    if grep -qE "\.$act[ }]" <<<"$t"; then
      [ -z "$focus" ] && return 0
      $A shell rm -f /sdcard/at.xml </dev/null; $A shell uiautomator dump /sdcard/at.xml </dev/null >/dev/null 2>&1
      f=$($A shell cat /sdcard/at.xml </dev/null 2>/dev/null | grep -o '<node [^>]*focused="true"[^>]*>' | head -1)
      if [ "$focus" = poster ]; then printf '%s' "$f" | grep -q 'class="android.widget.FrameLayout" package="dev.icaruslab.marquee" content-desc="[^"]' && return 0
      elif printf '%s' "$f" | grep -qF -e " text=\"$focus\"" -e "content-desc=\"$focus\""; then return 0; fi
    fi
    sleep 1
  done
  stop "AT:$1 not reached; on top: $t; focused: ${f:-unknown}"
}
key() { $A shell input keyevent "$1"; sleep 0.6; }
n=0
failed=""
# the steps come in on fd 3: adb reads stdin, and would swallow the rest of the file
while IFS= read -r line <&3; do
  case "$line" in ''|'#'*) continue ;; esac
  name=${line%%:*}; keys=${line#*:}
  want=""; ticks=""; desc=""; fdesc=""; nodesc=""; text=""; notext=""; fhas=""; flacks=""; order=""; topis=""; edge=""; toprow=""
  at=""
  for k in $keys; do
    case $k in
      LEFT|RIGHT|UP|DOWN|OK|BACK|PLAY|PAUSE|MENU|ESC|ENTER|SEARCHKEY|HOLD|DEL|TYPE:*) guard "${k%%:*}"; at="" ;;
    esac
    case $k in
      LEFT) key 21 ;; RIGHT) key 22 ;; UP) key 19 ;; DOWN) key 20 ;; OK) key 23 ;; BACK) key 4 ;;
      PLAY) key 126 ;; PAUSE) key 127 ;; MENU) key 82 ;; ESC) key 111 ;; ENTER) key 66 ;; SEARCHKEY) key 84 ;;
      HOLD) $A shell input keyevent --longpress 23; sleep 1 ;;
      AT:*) at_screen "${k#AT:}"; at=1 ;;
      WAIT*) sleep "${k#WAIT}" ;;
      READY:*) r=${k#READY:}; r=${r//_/ }; ok=""; until=$(( $(date +%s) + 15 ))
        while [ "$(date +%s)" -lt "$until" ]; do
          $A shell uiautomator dump /sdcard/r.xml >/dev/null 2>&1
          if $A shell cat /sdcard/r.xml 2>/dev/null | grep -o 'text="[^"]*"' | grep -qiF "$r"; then ok=1; break; fi
          sleep 0.5
        done
        if [ -z "$ok" ]; then failed="$failed $name"; echo "$name: READY:$r not on screen after 15 s; on screen:"
          $A shell cat /sdcard/r.xml 2>/dev/null | grep -o 'text="[^"][^"]*"' | sort -u | head -40; fi ;;
      # TRAKTQR: Settings with the Trakt sign-in open against the stand-in Trakt (tools/screens/trakt-standin.py); the dialog's QR link is logged by debug builds
      TRAKTQR) python3 "$(dirname "$0")/trakt-standin.py" trakt 18300 /dev/null "" pending </dev/null >/dev/null 2>&1 & TQP=$!; trap 'kill $TQP 2>/dev/null' EXIT; sleep 1
        $A shell am force-stop dev.icaruslab.marquee; $A logcat -c
        $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.HomeActivity --es testTrakt http://10.0.2.2:18300 --es testTraktId cid-test --es testTraktSecret sec-test --ez testSettings true --ez testTraktQr true >/dev/null; sleep 6
        if $A logcat -d -s MarqueeTrakt:D | grep -qF 'qr https://trakt.tv/activate?user_code=CODE1'; then echo "TRAKTQR: QR link logged"; else failed="$failed $name"; echo "$name: QR link https://trakt.tv/activate?user_code=CODE1 not logged"; fi ;;
      OPENLISTED) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.TitleActivity --es id tt0111161 --es type movie --es name "'Test_Film'" --ez testOnList true >/dev/null; sleep 6 ;;
      OPENRESUME) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.TitleActivity --es id tt0111161 --es type movie --es name "'Test_Film'" --el testResumeMs 600000 >/dev/null; sleep 6 ;;
      CWSHOW) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.HomeActivity --ez testLibrary true --es testShowType movie >/dev/null; sleep 6 ;;
      OPENSHOW) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.TitleActivity --es id tt0903747 --es type series --es name "'Breaking_Bad'" --es testWatched tt0903747:3:1 >/dev/null; sleep 6 ;;
      OPENSERIES:*) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.TitleActivity --es id "${k#OPENSERIES:}" --es type series --es name "'Show'" >/dev/null ;;
      ORDER:*) order=${k#ORDER:} ;;
      TOPIS:*) topis=${k#TOPIS:} ;;
      EDGE) edge=1 ;;
      TOPROW) toprow=1 ;;
      UPTO:*) t=${k#UPTO:}; t=${t//_/ }; got=""
        for i in 1 2 3 4 5 6; do
          key 19
          $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1 || { sleep 1; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; }
          if $A shell cat /sdcard/u.xml 2>/dev/null | grep -o '<node [^>]*focused="true"[^>]*>' | head -1 | grep -qF "text=\"$t\""; then got=1; break; fi
        done
        if [ -z "$got" ]; then failed="$failed $name"; echo "$name: UPTO:$t never focused"; fi ;;
      FOCUSHAS:*) fhas=${k#FOCUSHAS:}; fhas=${fhas//_/ } ;;
      FOCUSLACKS:*) flacks=${k#FOCUSLACKS:}; flacks=${flacks//_/ } ;;
      # PROVIDERS: the title page with the stand-in sources of tests/providers.sh (debug hook testProviders)
      PROVIDERS) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.HomeActivity --es testProviders 2 >/dev/null; sleep 2
        $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.TitleActivity --es id tt0111161 --es type movie --es name "'Test_Film'" >/dev/null; sleep 4 ;;
      PLAYSTATS|PLAYEP)
        if [ -z "${PLAYDIR:-}" ]; then
          PLAYDIR=$(dirname "$0")/tests   # holds stats-film.mp4, a 100 s test film (no ffmpeg needed on the runner)
          python3 -m http.server 8096 --directory "$PLAYDIR" </dev/null >/dev/null 2>&1 &
          trap 'kill $!' EXIT
          sleep 1
        fi
        $A shell am force-stop dev.icaruslab.marquee
        $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.PlayerActivity \
          --es stream "'{\"url\":\"http://10.0.2.2:8096/stats-film.mp4\",\"title\":\"Stats test\",$([ "$k" = PLAYEP ] && echo '"episode":"S1 E1",')\"plain\":true,\"accent\":\"#FF8A3D\"}'" >/dev/null
        sleep 12 ;;
      STATSBTN)
        # bring up the controls, walk Right to the stats button (checked by focus, not by count)
        $A shell input keyevent 20; sleep 0.7
        for i in 1 2 3 4 5 6 7 8 9 10; do
          [ "$($A shell dumpsys activity top | grep -E 'app:id/ctl_' | grep -E ' [A-Z.]F[A-Z.]{6} ' | grep -oE 'ctl_[a-z]+' | head -1)" = ctl_stats ] && break
          $A shell input keyevent 22; sleep 0.4
        done ;;
      TEXT:*) text=${k#TEXT:}; text=${text//_/ } ;;
      NOTEXT:*) notext=${k#NOTEXT:}; notext=${notext//_/ } ;;
      NODESC:*) nodesc=${k#NODESC:}; nodesc=${nodesc//_/ } ;;
      FOCUSDESC:*) fdesc=${k#FOCUSDESC:}; fdesc=${fdesc//_/ } ;;
      DESC:*) desc=${k#DESC:}; desc=${desc//_/ } ;;
      FOCUS:*) want=${k#FOCUS:}; want=${want//_/ } ;;
      TICKS) ticks=1 ;;
      DEL) $A shell input keyevent 67; sleep 0.3 ;;
      TYPE:*) $A shell input text "${k#TYPE:}"; sleep 1 ;;
      PROFILES) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.HomeActivity --es testProfile "''" --es testProfiles bea --es testMainName Ann >/dev/null; sleep 6 ;;
      # opened from the TV home screen with the start gate (as on the TV, signed out here): Who's watching? holds on it
      WHOSWATCHING) $A shell am force-stop dev.icaruslab.marquee; $A shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n dev.icaruslab.marquee/dev.icaruslab.marquee.marquee.HomeActivity --ez testSplash true >/dev/null; sleep 4 ;;
      START) $A shell am force-stop dev.icaruslab.marquee; $A shell monkey -p dev.icaruslab.marquee -c android.intent.category.LEANBACK_LAUNCHER --pct-syskeys 0 1 >/dev/null 2>&1 ;;
      *) echo "unknown key $k"; exit 1 ;;
    esac
  done
  sleep 1.5
  n=$((n + 1)); f=$(printf '%02d-%s' "$n" "$name")
  $A exec-out screencap -p > "$OUT/$f.png"
  # a playing video can make a dump fail ("could not get idle state"): try again
  for try in 1; do
    $A shell rm -f /sdcard/ui.xml
    $A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && $A pull /sdcard/ui.xml "$OUT/$f.xml" >/dev/null 2>&1 && break
    sleep 1
  done
  # the season chips' edge fade needs the raw screen (read by check.py), taken at once
  if [ -n "$edge" ]; then $A exec-out screencap > "$OUT/$f.raw"; fi
  # TICKS: list the ticked (selected) chips and tabs on screen, for the log
  if [ -n "${ticks:-}" ]; then echo "$name ticked: $(grep -o '<node [^>]*selected="true"[^>]*>' "$OUT/$f.xml" 2>/dev/null | grep -o ' text="[^"]*"' | sed 's/ text=//' | tr '\n' ' ')"; fi
  # DESC:<words> checks that a view on screen has exactly that content description
  if [ -n "$desc" ] && ! grep -qF "content-desc=\"$desc\"" "$OUT/$f.xml" 2>/dev/null; then failed="$failed $f"; echo "$f: DESC:$desc not on screen; on screen: $(grep -o 'content-desc="[^"][^"]*"' "$OUT/$f.xml" | sort -u | tr '\n' ' ') texts: $(grep -o ' text="[^"][^"]*"' "$OUT/$f.xml" | sort -u | head -30 | tr '\n' ' ')"; fi
  # TEXT:<words>: a text on screen contains them; NOTEXT:<words>: none does
  if [ -n "$text" ] && ! grep -o ' text="[^"]*"' "$OUT/$f.xml" 2>/dev/null | grep -qiF "$text"; then failed="$failed $f"; echo "$f: TEXT:$text not on screen; texts: $(grep -o ' text="[^"][^"]*"' "$OUT/$f.xml" | sort -u | head -60 | tr '\n' ' ')"; fi
  if [ -n "$notext" ] && grep -o ' text="[^"]*"' "$OUT/$f.xml" 2>/dev/null | grep -qiF "$notext"; then failed="$failed $f"; echo "$f: NOTEXT:$notext is on screen:"; grep -o ' text="[^"]*"' "$OUT/$f.xml" | grep -iF "$notext"; fi
  # NODESC:<words>: no view on screen has exactly that content description
  if [ -n "$nodesc" ] && grep -qF "content-desc=\"$nodesc\"" "$OUT/$f.xml" 2>/dev/null; then failed="$failed $f"; echo "$f: NODESC:$nodesc is on screen"; fi
  # FOCUSDESC:<words>: the focused view has exactly that content description (icon chips have no text)
  if [ -n "$fdesc" ] && ! grep -o '<node [^>]*focused="true"[^>]*>' "$OUT/$f.xml" 2>/dev/null | head -1 | grep -qF "content-desc=\"$fdesc\""; then failed="$failed $f"; echo "$f: FOCUSDESC:$fdesc failed, focused: $(grep -o '<node [^>]*focused="true"[^>]*>' "$OUT/$f.xml" | head -1 | grep -o 'content-desc="[^"]*"')"; fi
  # FOCUSHAS / FOCUSLACKS: words in the focused view's content description
  fd=$(grep -o '<node [^>]*focused="true"[^>]*>' "$OUT/$f.xml" 2>/dev/null | head -1 | grep -o 'content-desc="[^"]*"')
  if [ -n "$fhas" ] && ! printf '%s' "$fd" | grep -qF "$fhas"; then failed="$failed $f"; echo "$f: FOCUSHAS:$fhas failed, focused: ${fd:-none}"; fi
  if [ -n "$flacks" ] && printf '%s' "$fd" | grep -qF "$flacks"; then failed="$failed $f"; echo "$f: FOCUSLACKS:$flacks failed, focused: ${fd:-none}"; fi
  if [ -n "$order" ] && ! python3 "$(dirname "$0")/check.py" order "$OUT/$f.xml" "$order"; then failed="$failed $f"; echo "$f: ORDER:$order failed"; fi
  if [ -n "$toprow" ] && ! python3 "$(dirname "$0")/check.py" toprow "$OUT/$f.xml"; then failed="$failed $f"; echo "$f: TOPROW failed"; fi
  if [ -n "$edge" ]; then python3 "$(dirname "$0")/check.py" edge "$OUT/$f.xml" "$OUT/$f.raw" || { failed="$failed $f"; echo "$f: EDGE failed"; }; rm -f "$OUT/$f.raw"; fi
  if [ -n "$topis" ]; then
    got=""; top=""; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
      top=$($A shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity")
      if printf '%s' "$top" | grep -q "$topis"; then got=1; break; fi
      sleep 0.5
    done
    if [ -z "$got" ]; then failed="$failed $f"; echo "$f: TOPIS:$topis not on top after 10 s, top: $top"; else echo "$f: top is $top"; fi
  fi
  if [ -n "$want" ]; then
    got=$(grep -o '<node [^>]*focused="true"[^>]*>' "$OUT/$f.xml" 2>/dev/null | head -1)
    if [ "$want" = poster ]; then pat='class="android.widget.FrameLayout" package="dev.icaruslab.marquee" content-desc="[^"]'; else pat="text=\"$want\""; fi
    if ! printf '%s' "$got" | grep -q "$pat"; then failed="$failed $f"; echo "$f: FOCUS:$want failed, focused: ${got:-nothing}"; fi
  fi
  echo "$f"
done 3< "$STEPS"
if [ -n "$failed" ]; then echo "focus checks failed:$failed"; exit 1; fi
