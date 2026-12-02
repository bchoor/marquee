#!/usr/bin/env bash
# One screenshot of the stats panel (details closed) while tests/stats-film.mp4 plays, for comparing a change to the
# panel with main: the Test workflow runs this on main's app ("before") and on the branch ("after"). About 20 s.
OUT=${OUT:-screens}
HERE=$(cd "$(dirname "$0")" && pwd)
STEPS=$(mktemp)
printf 'panel: PLAYSTATS STATSBTN OK WAIT3\n' > "$STEPS"
OUT="$OUT/stats-panel" bash "$HERE/../capture.sh" "$STEPS"
ls -l "$OUT/stats-panel"
[ -s "$OUT/stats-panel/01-panel.png" ]
