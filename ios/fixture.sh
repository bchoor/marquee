#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -eu
# Remux the bundled synthetic clip with monotonic PTS instead of repeating an eight-second segment.
cd "$(dirname "$0")"
ffmpeg -loglevel error -y -i Marquee/signal.mp4 -map 0:v:0 -map 0:a:0 -c copy -hls_time 5 -hls_playlist_type vod -hls_flags single_file SampleHLS/continuous.m3u8
