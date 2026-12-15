package scrub

import (
	"errors"
	"io"
	"net/http"
	"os"
	"strconv"
)

// A set's pictures sit on a 10 s grid, but each picture is a keyframe, whose real time is
// seldom on the grid. The client sends those real times beside the pictures: one
// little-endian uint32 per spot, in ms, 0xFFFFFFFF for a spot without a picture. The
// server keeps the bytes as they come (times.bin for a full set, part.times for a part
// set) and gives them back; a set made before this has none and is served as before.
const maxTimesBytes = 4 << 20

// ServeTimesPut answers PUT /scrub/{fileKey}.times and .part.times.
func (s *Service) ServeTimesPut(w http.ResponseWriter, r *http.Request, key string, part bool) {
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxTimesBytes))
	if err != nil || len(body) == 0 || len(body)%4 != 0 {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "not a list of times"}, 0)
		return
	}
	name := timesFile
	ok := s.has(key) != nil && !exists(s.st.path(key, timesFile))
	if part {
		name = partTimes
		ok = s.has(key) == nil && exists(s.st.path(key, partFile))
	}
	if !ok {
		writeJSON(w, http.StatusOK, map[string]any{"kept": true}, 0)
		return
	}
	if err := writeAtomic(s.st.path(key, name), body, 0o644); err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "cannot write data folder"}, 0)
		return
	}
	s.log.Info("scrub times handed in", "key", key, "spots", len(body)/4, "part", part)
	writeJSON(w, http.StatusOK, map[string]any{"spots": len(body) / 4}, 0)
}

// ServeTimes answers GET /scrub/{fileKey}.times and .part.times: the times of the set
// (or part set) the matching .bif request serves, or 404.
func (s *Service) ServeTimes(w http.ResponseWriter, r *http.Request, key string, part bool) {
	path := ""
	if part {
		if best := s.bestPart(r, key); best != "" && exists(s.st.path(best, partTimes)) {
			path = s.st.path(best, partTimes)
		}
	} else if m := s.has(key); m != nil && exists(s.st.path(key, timesFile)) {
		path = s.st.path(key, timesFile)
	} else if title, d := r.URL.Query().Get("title"), r.URL.Query().Get("durationMs"); titleRE.MatchString(title) && d != "" {
		if dur, _ := strconv.ParseInt(d, 10, 64); dur > 0 && s.reuseNow(key, title, dur) && exists(s.st.path(key, timesFile)) {
			path = s.st.path(key, timesFile)
		}
	}
	if path == "" {
		writeJSON(w, http.StatusNotFound, map[string]string{"error": "no times"}, 0)
		return
	}
	if _, err := os.Stat(path); errors.Is(err, os.ErrNotExist) {
		writeJSON(w, http.StatusNotFound, map[string]string{"error": "no times"}, 0)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", "application/octet-stream")
	http.ServeFile(w, r, path)
}
