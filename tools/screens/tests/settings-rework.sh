#!/usr/bin/env bash
# Settings rework (Bikram, 2026-12-03, mockup approved 10:11 PT), criteria C1-C10, under 2 minutes.
# Read from the debug log tag MarqueeSettings ("section <name>: <row>=<value> | ..."), MarqueeOrder, and uiautomator dumps.
#  C1 the list: Profiles, Player, Audio & subtitles, Stream list, Add-ons, Home, Ratings & tracking, Local library, Live TV, App
#     (Live TV added 2026-12-07 at Bikram's ask: channel playlist and guide moved there from Local library)
#  C2 Profiles rows; OK on Watching now opens Who's watching? with Manage profiles
#  C4 OK on Load ahead opens the "Load ahead" list; Down to the last (60 s), OK saves it; Back on the list changes nothing
#  C3 Left from Load ahead puts focus on "Player", Load ahead still 60 s
#  C5 Right on a row changes nothing; OK on a switch flips it
#  C6 OK on Scrub steps opens a tick list of 5 steps; a tick is saved
#  C7 OK on an add-on opens Move / Home catalogs / Sources & subtitles; Move, Down, OK saves the order
#  C8 Ratings & tracking rows; no Trakt app or TMDB key row anywhere
#  C9 Home says its rows come from the add-ons; no Arrange rows
#  C10 every section's row titles = v0.2.49's minus the 3 removed rows
set -u
OUT=${OUT:-screens}
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
mkdir -p "$OUT"
T1=$(date +%s)
res() { if [ "$2" = 1 ]; then echo "PASS $1: $3"; else echo "FAIL $1: $3"; fi >> "$OUT/result.txt"; tail -1 "$OUT/result.txt"; }
log() { $A logcat -d -s MarqueeSettings:D MarqueeOrder:D | sed -n -E 's/.*Marquee(Settings|Order)[^:]*: //p'; }
last() { log | grep "^section $1:" | tail -1 | sed "s/^section $1: //"; }
titles() { last "$1" | sed 's/=[^|]*//g; s/ *| */|/g; s/ *$//'; }
key() { $A shell input keyevent "$1"; sleep 0.5; }
dump() { $A shell rm -f /sdcard/u.xml; $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml 2>/dev/null; }
focus_desc() { dump | tr '>' '\n' | grep 'focused="true"' | grep -o 'content-desc="[^"]*"' | head -1; }
shot() { $A shell screencap -p /sdcard/s.png; $A pull /sdcard/s.png "$OUT/$1.png" >/dev/null; }

$A shell am force-stop $PKG; $A logcat -c
$A shell am start -n $HOME_ACT --ez testAddons true --es testTraktId test-id --es testTmdbKey test-key --es testSettings 1 >/dev/null; sleep 3

# C1, C8, C9, C10: Down through the list, each section logs its rows
home_xml=""
for n in 1 2 3 4 5 6 7 8 9; do key 20; [ $n = 5 ] && { home_xml=$(dump); shot c9-home; }; done
[ -n "$(titles Add-ons)" ] || { sleep 2; key 19; key 20; }
order=$(log | grep -o '^section [^:]*' | sed 's/^section //' | awk '!s[$0]++' | paste -sd'|' -)
want='Profiles|Player|Audio & subtitles|Stream list|Add-ons|Home|Ratings & tracking|Local library|Live TV|App'
[ "$order" = "$want" ] && res C1 1 "$order" || res C1 0 "'$order'"
rt=$(titles "Ratings & tracking")
all=$(log | grep '^section ')
if [ "$rt" = "IMDb score|Trakt account|Show Trakt rows on Home|Built in, no key needed|Browse rows on Home" ] && ! echo "$all" | grep -qE 'Trakt app|TMDB key'; then res C8 1 "$rt"; else res C8 0 "'$rt'"; fi
case "$home_xml" in *"Rows come from your add-ons"*) h=$(titles Home); case "$h" in *Arrange*) res C9 0 "'$h'";; *) res C9 1 "$h";; esac;; *) res C9 0 "no add-ons line";; esac
ok=1; detail=""
chk() { t=$(titles "$1"); [ "$t" = "$2" ] || { ok=0; detail="$detail [$1: '$t']"; }; }
chk Profiles "Watching now|Nuvio account|Stremio account"
chk Player "Load ahead|Memory cap|Start playing after|Scrub steps|Autoplay next episode|Skip intros|Stop after|Resume where I left off"
chk "Audio & subtitles" "Audio language|Convert TrueHD|Convert DTS|Sound output|Night mode|Subtitles|Subtitle language|In the file first|SDH first|Size|Background|Match frame rate"
chk "Stream list" "Resolution|Must have|Sources per resolution|Largest 4K file|Largest 1080p file|Hide CAM, TS and screeners|Hide 720p when 1080p exists|Instant sources first"
chk Home "Pages|Continue watching first|Rows on Home|Hide what I've watched|Play the trailer in the banner"
chk "Local library" "Media server|Media server account|Show Jellyfin rows on Home|Prefer my copy|Server address"
chk "Live TV" "Channel playlist|Channel guide"
chk App "Screensaver|Stream stats overlay|Send log|Version"
res C10 $ok "rows as v0.2.49 minus Trakt app, TMDB key, Arrange rows$detail"

# C7: Add-ons (5 up from App), first add-on, OK: the list; Move, Down, OK
key 19; key 19; key 19; key 19; key 19; sleep 1; key 22; key 23; x=$(dump); shot c7-menu
case "$x" in *'text="Move"'*'text="Sources &amp; subtitles: On"'*) m=1;; *) m=0;; esac
key 23; key 20; key 23; sleep 0.5
o=$(log | grep -o '^order: .*' | tail -1)
[ "$m" = 1 ] && [ -n "$o" ] && res C7 1 "list Move/Sources & subtitles; $o" || res C7 0 "list=$m '$o'"
key 21

# C2: Profiles, Right, OK on Watching now
key 19; key 19; key 19; key 19; key 22; key 23; sleep 1; x=$(dump | tr 'A-Z' 'a-z'); shot c2-whos-watching
case "$x" in *"watching?"*"manage profiles"*) res C2 1 "Who's watching? with Manage profiles; rows $(titles Profiles)";; *) res C2 0 "no Who's watching? list: $(echo "$x" | grep -o 'text="[^"]*"' | head -8 | paste -sd, -)";; esac
key 4; key 21

# C4: Player, Right (Load ahead), OK: the list; Back changes nothing; OK, Down, Down, OK saves 60 s
key 20; key 22; key 23; x=$(dump); shot c4-load-ahead
n=$(echo "$x" | tr '>' '\n' | grep CheckedTextView | grep -o 'text="[^"]*"' | paste -sd, -)
key 4; b=$(log | grep -c '^set buf_sec')
key 23; key 20; key 20; key 20; key 20; key 23; sleep 0.5
s=$(log | grep '^set buf_sec' | tail -1); v=$(last Player | grep -o 'Load ahead=[^|]*' | sed 's/ *$//')
case "$x|$n|$b|$s|$v" in *'Load ahead'*'|text="15 s",text="30 s",text="45 s",text="60 s"|0|set buf_sec=60 s|Load ahead=60 s') res C4 1 "$n; Back: no change; picked: $v";; *) res C4 0 "'$n' back=$b '$s' '$v'";; esac

# C5: Right on Load ahead, Left/Right on a switch change nothing; OK flips it
key 22; key 20; key 20; key 20; key 20; key 22
r=$(log | grep -c '^set '); a1=$(last Player | grep -o 'Autoplay next episode=[a-z]*')
key 23; sleep 0.3; a2=$(last Player | grep -o 'Autoplay next episode=[a-z]*'); key 23
[ "$r" = 1 ] && [ "$a1" = "Autoplay next episode=on" ] && [ "$a2" = "Autoplay next episode=off" ] && res C5 1 "Right: no change; OK: on -> off" || res C5 0 "sets=$r '$a1' '$a2'"

# C6: Up to Scrub steps, OK: tick list, tick the first, OK
key 19; key 23; x=$(dump); shot c6-scrub-steps
c=$(echo "$x" | grep -o 'class="android.widget.CheckedTextView"' | wc -l)
key 23; t=$(log | grep '^tick Scrub steps' | tail -1); key 4
case "$x" in *'Scrub steps'*) [ "$c" = 5 ] && [ -n "$t" ] && res C6 1 "5 ticks; $t" || res C6 0 "items=$c '$t'";; *) res C6 0 "no Scrub steps list";; esac

# C3: back up to Load ahead (60 s), Left: focus on Player, still 60 s
key 19; key 19; key 19; key 21; f=$(focus_desc); v=$(last Player | grep -o 'Load ahead=[^|]*' | sed 's/ *$//'); shot c3-left-exits
[ "$f" = 'content-desc="Player"' ] && [ "$v" = "Load ahead=60 s" ] && res C3 1 "$f, $v" || res C3 0 "'$f' '$v'"

$A shell am start -n $HOME_ACT --ez testAddons false >/dev/null
echo "test took $(( $(date +%s) - T1 )) s" | tee -a "$OUT/result.txt"
grep -q '^FAIL' "$OUT/result.txt" && exit 1 || exit 0
