#!/usr/bin/env bash
# Fetches the open films for the README demo and cuts everything the demo stand-ins serve (tools/demo/README.md).
# Blender open movies, Creative Commons Attribution: Big Buck Bunny, Sintel, Tears of Steel (CC BY 3.0), Elephants Dream (CC BY 2.5).
# Usage: prep.sh DEMO_DIR [LIVE_BASE]   (about 5.5 GB; files already there are kept)
set -eu
DIR=${1:?DEMO_DIR}; LIVE_BASE=${2:-http://10.0.2.2:8098}
# download.blender.org answers scripts with a Cloudflare check (403), so the films come from Blender's NLUUG mirror,
# Elephants Dream from the Internet Archive's 1080p master; the 720p/576p copies the stand-in lists are cut here.
B=https://ftp.nluug.nl/pub/graphics/blender
ED_SRC=https://archive.org/download/ElephantsDream/ed_hd.avi
mkdir -p "$DIR/media" "$DIR/art" "$DIR/live/h" "$DIR/live/h1080"
cd "$DIR/media"
fetch() { # path on the mirror or a full URL; a .zip is unpacked
  local f u; f=$(basename "$1" .zip); case "$1" in http*) u=$1;; *) u=$B/$1;; esac
  [ -s "$f" ] && return 0
  echo "fetching $f"
  curl -fL --retry 3 -o "$(basename "$1")" "$u"
  case "$1" in *.zip) unzip -o -j -q "$(basename "$1")" && rm -f "$(basename "$1")";; esac
}
fetch demo/movies/BBB/bbb_sunflower_2160p_30fps_normal.mp4.zip
fetch demo/movies/BBB/bbb_sunflower_1080p_30fps_normal.mp4.zip
fetch demo/movies/Sintel.2010.1080p.mkv
fetch demo/movies/Sintel.2010.720p.mkv.zip
fetch demo/movies/ToS/tears_of_steel_1080p.mov.zip
fetch demo/movies/ToS/tears_of_steel_720p.mov
fetch "$ED_SRC"
scaled() { # source width:height out
  [ -s "$3" ] && return 0
  echo "cutting $3"
  ffmpeg -loglevel error -y -i "$1" -vf "scale=$2" -c:v libx264 -preset veryfast -crf 20 -pix_fmt yuv420p -c:a aac -b:a 160k -ac 2 -video_track_timescale 24000 -movflags +faststart "$3"
}
scaled bbb_sunflower_1080p_30fps_normal.mp4 1280:720 big_buck_bunny_720p_h264.mov
scaled ed_hd.avi 1280:720 elephantsdream-720-h264-st-aac.mov
scaled ed_hd.avi 1024:576 elephantsdream-1024-h264-st-aac.mov
ls -l

# posters (2:3) and backdrops (16:9) from each film's own frames
cut() { # key file seconds
  [ -s "$DIR/art/$1-poster.jpg" ] && return 0
  ffmpeg -loglevel error -y -ss "$3" -i "$2" -frames:v 1 -vf "scale=-2:1080,crop=720:1080,scale=500:750" -q:v 3 "$DIR/art/$1-poster.jpg"
  ffmpeg -loglevel error -y -ss "$3" -i "$2" -frames:v 1 -vf "scale=1280:720:force_original_aspect_ratio=increase,crop=1280:720" -q:v 3 "$DIR/art/$1-backdrop.jpg"
}
cut bbb bbb_sunflower_1080p_30fps_normal.mp4 70
cut sintel Sintel.2010.1080p.mkv 200
cut tos tears_of_steel_1080p.mov 120
cut ed elephantsdream-720-h264-st-aac.mov 300

# live: 240 s of Tears of Steel as 2 s segments of about 8 Mbps, 720p and 1080p, for tools/screens/live-cushion-standin.py
cd "$DIR/live"
if [ ! -s h1080/s100.ts ]; then
  for size in 1280x720:h 1920x1080:h1080; do
    ffmpeg -loglevel error -y -ss 60 -t 240 -i "$DIR/media/tears_of_steel_1080p.mov" -vf "scale=${size%%:*},fps=25" \
      -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -keyint_min 50 -sc_threshold 0 \
      -b:v 8M -minrate 8M -maxrate 8M -bufsize 4M -x264-params nal-hrd=cbr -c:a aac -b:a 128k -ac 2 \
      -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename "${size##*:}/s%d.ts" "${size##*:}/all.m3u8" &
  done
  wait
fi
ffmpeg -loglevel error -y -i "$DIR/art/tos-backdrop.jpg" -frames:v 1 -vf "crop=720:720,scale=200:200" logo.png
# the Live TV tour (Bikram, 2026-12-09: groups, playlists, favourites, recents, sources and a guide): 90 s of each film as
# its own channel's segments, 720p and 1080p (f/<film>/h720, f/<film>/h1080), and a logo from its own frames
for film in bbb:bbb_sunflower_1080p_30fps_normal.mp4:60 sintel:Sintel.2010.1080p.mkv:120 ed:ed_hd.avi:200 tos:tears_of_steel_1080p.mov:300; do
  key=${film%%:*}; rest=${film#*:}; src=${rest%%:*}; at=${rest##*:}
  [ -s "f/$key/h1080/s40.ts" ] && continue
  mkdir -p "f/$key/h720" "f/$key/h1080"
  for size in 1280x720:h720:5M 1920x1080:h1080:8M; do
    IFS=: read -r wh d rate <<< "$size"
    ffmpeg -loglevel error -y -ss "$at" -t 90 -i "$DIR/media/$src" -vf "scale=$wh,fps=25" \
      -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -keyint_min 50 -sc_threshold 0 -b:v "$rate" -maxrate "$rate" -bufsize 4M \
      -c:a aac -b:a 128k -ac 2 -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename "f/$key/$d/s%d.ts" "f/$key/$d/all.m3u8" &
  done
  wait
  ffmpeg -loglevel error -y -i "$DIR/art/$key-backdrop.jpg" -frames:v 1 -vf "crop=720:720,scale=200:200" "f/$key/logo.png"
done
# Our playlist: the Open Movies group (three channels, each with three sources: 720p English 10 Mbps, 1080p Spanish 10 Mbps,
# 1080p English 24 Mbps) and the tour's Animation and Sci-Fi groups; a second playlist, Open Archive (its groups written
# "Open Archive / <group>", as Live TV names an added playlist's groups). A channel's sources: /f/<film>/<height>-<lang>-<mbps>/.
# The guide (epg.xml.gz) is written by demo.sh live-tv, around the time of the recording.
ch() { # tvg-id group name film source...
  local id=$1 g=$2 name=$3 film=$4; shift 4
  for s in "$@"; do printf '#EXTINF:-1 tvg-id="%s" tvg-logo="%s/f/%s/logo.png" group-title="%s",%s\n%s/f/%s/%s/index.m3u8\n' "$id" "$LIVE_BASE" "$film" "$g" "$name" "$LIVE_BASE" "$film" "$s"; done
}
{
  echo "#EXTM3U url-tvg=\"$LIVE_BASE/epg.xml.gz\""
  for n in 1 2 3; do
    for s in m/720-en-10 m/1080-es-10 m/1080-en-24; do
      printf '#EXTINF:-1 tvg-id="open%d" tvg-logo="%s/logo.png" group-title="Open Movies",Open Movies %d\n%s/%s/index.m3u8\n' "$n" "$LIVE_BASE" "$n" "$LIVE_BASE" "$s"
    done
  done
  ch bunny Animation "Bunny Toons" bbb 720-en-8 1080-en-16
  ch sintel Animation "Dragon Tales" sintel 1080-en-16 720-es-8
  ch dream Animation "Dream Machine" ed 720-en-8
  ch robots Sci-Fi "Robot Watch" tos 1080-en-16 720-en-8 1080-es-16
  ch machines Sci-Fi "Machine Hour" ed 1080-en-16 720-en-8
  ch classic "Open Archive / Classics" "Archive Classics" bbb 720-en-8 1080-en-16
  ch fantasy "Open Archive / Classics" "Archive Fantasy" sintel 720-en-8
  ch future "Open Archive / Loops" "Future Loop" tos 1080-en-16 720-en-8
} > playlist.m3u
echo "ready: $DIR"
