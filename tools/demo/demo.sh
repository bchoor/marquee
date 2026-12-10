#!/usr/bin/env bash
# README demo clips on an emulator, from open films only (tools/demo/README.md).
#   demo.sh serve DEMO_DIR      start both stand-ins (films and add-ons on 8096, live channels on 8098)
#   demo.sh home                open Marquee on the demo add-ons (stand-in account, no other sign-in)
#   demo.sh title ID            open a film's page (openfilm:bbb, openfilm:sintel, openfilm:tos, openfilm:ed)
#   demo.sh live                open Live TV on the demo channels, source 1 stalling 20 s from 3 s in
#   demo.sh live-tv             open Live TV for the tour: two playlists, their groups, a guide written for now, two channels already watched
#   demo.sh rec NAME SECONDS    record the screen to NAME.mp4 (here)
#   demo.sh gif NAME [WIDTH]    NAME.mp4 to NAME.gif (12 fps, default 800 px wide, yellow progress bar)
#   demo.sh chapters OUT.gif "Label=clip.gif[@speed]" ...   one GIF from several clips, each a chapter (its label in a corner),
#                               one progress bar over the whole with a tick at each chapter (Bikram, 2026-12-09)
set -eu
A="adb ${ADB_SERIAL:+-s $ADB_SERIAL}"
PKG=dev.icaruslab.marquee
HOME_ACT=$PKG/dev.icaruslab.marquee.marquee.HomeActivity
TITLE_ACT=$PKG/dev.icaruslab.marquee.marquee.TitleActivity
HERE=$(cd "$(dirname "$0")" && pwd)
STATE=${TMPDIR:-/tmp}/marquee-demo
mkdir -p "$STATE"
case "${1:-}" in
  serve)
    DIR=$(cd "${2:?DEMO_DIR}" && pwd)
    for p in "$STATE"/*.pid; do [ -f "$p" ] && kill "$(cat "$p")" 2>/dev/null; rm -f "$p"; done
    python3 "$HERE/demo-server.py" 8096 "$DIR" </dev/null >"$STATE/films.log" 2>&1 & echo $! > "$STATE/films.pid"
    rm -f "$DIR/live/gap"; : > "$STATE/live.log"
    python3 "$HERE/../screens/live-cushion-standin.py" 8098 "$STATE/live.log" "$DIR/live" </dev/null >/dev/null 2>&1 & echo $! > "$STATE/live.pid"
    echo "$DIR" > "$STATE/dir"; sleep 1
    curl -s -o /dev/null -w "films %{http_code}\n" http://127.0.0.1:8096/films/manifest.json
    curl -s -o /dev/null -w "live %{http_code}\n" http://127.0.0.1:8098/playlist.m3u ;;
  home)
    $A shell am force-stop $PKG
    $A shell am start -n $HOME_ACT --es testStremio http://10.0.2.2:8096/api --es testProfile "''" --ez testAddons false >/dev/null ;;
  title)
    $A shell am start -n $TITLE_ACT --es id "${2:?ID}" --es type movie >/dev/null ;;
  live)
    DIR=$(cat "$STATE/dir")
    $A shell am force-stop $PKG
    $A shell "run-as $PKG rm -f files/live-playlist.m3u"
    $A shell am start -n $HOME_ACT --es testLive http://10.0.2.2:8098 --es testLiveRecent "'Open Movies|open1'" --es testLiveLast "'Open Movies|open1'" --ez testLiveOpen true >/dev/null
    sleep 3; echo "$(( $(date +%s) + 20 )) /m/720-en-10/" > "$DIR/live/gap" ;;
  live-tv)
    DIR=$(cat "$STATE/dir")
    python3 "$HERE/live-guide.py" "$DIR/live/epg.xml.gz"
    $A shell am force-stop $PKG
    $A shell "run-as $PKG sh -c 'rm -f files/live-playlist*.m3u files/live-epg.xml.gz'"
    $A shell am start -n $HOME_ACT --es testLive http://10.0.2.2:8098 --es testLiveRecent "'Animation|sintel,Sci-Fi|machines'" --es testLiveLast "'Animation|bunny'" --ez testLiveOpen true >/dev/null ;;
  rec)
    NAME=${2:?NAME}; SECS=${3:?SECONDS}
    $A shell rm -f /sdcard/demo.mp4
    $A shell screenrecord --time-limit "$SECS" --bit-rate 8000000 /sdcard/demo.mp4
    $A pull /sdcard/demo.mp4 "$NAME.mp4" >/dev/null && echo "$NAME.mp4" ;;
  gif)
    NAME=${2:?NAME}; W=${3:-800}
    # a yellow bar fills along the bottom as the clip plays, so each loop's end is clear (Bikram, 2026-12-09)
    D=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$NAME.mp4")
    ffmpeg -loglevel error -y -i "$NAME.mp4" -f lavfi -i "color=c=0xFFC400:s=${W}x6" -filter_complex \
      "[0:v]fps=12,scale=$W:-2:flags=lanczos[v];[v][1:v]overlay=x='-W+W*min(1,(t+1/12)/$D)':y=H-6:eval=frame:shortest=1,split[a][b];[a]palettegen=stats_mode=full[p];[b][p]paletteuse=dither=bayer:bayer_scale=4:diff_mode=rectangle" "$NAME.gif"
    ls -l "$NAME.gif" ;;
  chapters)
    OUTGIF=${2:?OUT.gif}; shift 2; N=$#; T=$(mktemp -d); i=0; ins=""; total=0; ticks=""
    FONT=${FONT:-$(fc-match -f '%{file}' 'Inter:bold' 2>/dev/null || echo /System/Library/Fonts/Helvetica.ttc)}
    for c in "$@"; do
      i=$((i+1)); label=${c%%=*}; clip=${c#*=}; sp=1
      case "$clip" in *@*) sp=${clip##*@}; clip=${clip%@*};; esac  # "Label=clip.gif@1.5" plays it 1.5x
      # each clip loses its own bar (the bottom 6 px) and gets its chapter label, bottom right
      ffmpeg -loglevel error -y -i "$clip" -vf "setpts=PTS/$sp,fps=10,crop=iw:ih-6:0:0,scale=800:444,setsar=1,drawtext=fontfile=$FONT:text='$i/$N  $label':fontsize=20:fontcolor=white:box=1:boxcolor=0x0B1026@0.75:boxborderw=10:x=w-tw-22:y=h-th-26" \
        -c:v libx264 -crf 16 -pix_fmt yuv420p "$T/$i.mp4"
      d=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$T/$i.mp4")
      total=$(python3 -c "print($total+$d)"); ins="$ins -i $T/$i.mp4"
      echo "$d" >> "$T/list"; echo "$i/$N $label $d s"
    done
    # tick positions as fractions of the whole
    ticks=""; acc=0
    n=0; while read -r d; do n=$((n+1)); [ "$n" -gt 1 ] && ticks="$ticks,drawbox=x=$(python3 -c "print(int(800*$acc/$total))"):y=ih-6:w=3:h=6:color=white:t=fill"; acc=$(python3 -c "print($acc+$d)"); done < "$T/list"
    cat=""; for n in $(seq 1 $N); do cat="$cat[$((n-1)):v]"; done
    ffmpeg -loglevel error -y $ins -f lavfi -i "color=c=0xFFC400:s=800x6" -filter_complex \
      "${cat}concat=n=$N:v=1:a=0,pad=800:450:0:0:color=0x2A2F45[v];[v][$N:v]overlay=x='-W+W*min(1,(t+0.1)/$total)':y=H-6:eval=frame:shortest=1$ticks,split[a][b];[a]palettegen=stats_mode=full:max_colors=96[p];[b][p]paletteuse=dither=none:diff_mode=rectangle" \
      -r 10 "$OUTGIF"
    ls -l "$OUTGIF"; rm -rf "$T" ;;
  *) sed -n 2,11p "$0"; exit 1 ;;
esac
