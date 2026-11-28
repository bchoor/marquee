package httpapi

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/bchoor/marquee-server/internal/movielib"
	"github.com/bchoor/marquee-server/internal/usage"
)

// movielibReleases: GET /movielib/releases?tmdb=<id>. Adds the film to movielib
// unmonitored (no search, nothing downloads) when it is not there yet, then
// lists its releases from every indexer, ranked, the best one marked.
func (s *server) movielibReleases(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	tmdb, err := strconv.Atoi(r.URL.Query().Get("tmdb"))
	if err != nil || tmdb <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "tmdb id required"})
		return
	}
	m, err := s.movielib.Ensure(r.Context(), tmdb)
	if err != nil {
		s.movielibErr(w, err)
		return
	}
	rels, err := s.movielib.Releases(r.Context(), m.ID)
	if err != nil {
		s.movielibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"movieId": m.ID, "hasFile": m.HasFile, "releases": rels})
}

// movielibGrab: POST /movielib/grab {movieId, guid, indexerId}.
func (s *server) movielibGrab(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	var b struct {
		MovieID   int    `json:"movieId"`
		GUID      string `json:"guid"`
		IndexerID int    `json:"indexerId"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&b); err != nil || b.MovieID <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "movieId, guid and indexerId required"})
		return
	}
	if err := s.movielib.Grab(r.Context(), b.MovieID, b.GUID, b.IndexerID); err != nil {
		s.movielibErr(w, err)
		return
	}
	s.Grabs.note(b.MovieID, usage.ClientOf(r.Context()))
	select {
	case downloads.kick <- struct{}{}:
	default:
	}
	s.Log.Info("movielib grab", "movieId", b.MovieID, "indexerId", b.IndexerID)
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"ok": true})
}

// movielibQueue: GET /movielib/queue.
func (s *server) movielibQueue(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	q, err := s.movielib.Queue(r.Context())
	if err != nil {
		s.movielibErr(w, err)
		return
	}
	for i := range q {
		q[i].AskedBy = s.Grabs.who(q[i].MovieID)
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"queue": q})
}

func (s *server) movielibErr(w http.ResponseWriter, err error) {
	var re *movielib.Error
	if errors.As(err, &re) {
		writeJSON(w, re.Status, "no-store", map[string]string{"error": re.Msg})
		return
	}
	s.Log.Warn("movielib", "err", err)
	writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "movielib failed"})
}
