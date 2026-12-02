package httpapi

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"

	"github.com/bchoor/marquee/server/internal/movielib"
	"github.com/bchoor/marquee/server/internal/usage"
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
		Protocol  string `json:"protocol"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&b); err != nil || b.MovieID <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "movieId, guid and indexerId required"})
		return
	}
	if err := s.movielib.Grab(r.Context(), b.MovieID, b.GUID, b.IndexerID); err != nil {
		s.movielibErr(w, err)
		return
	}
	s.grabbed(b.MovieID, r)
	s.Log.Info("movielib grab", "movieId", b.MovieID, "indexerId", b.IndexerID)
	client := ""
	if b.Protocol != "" {
		client = s.movielib.ClientFor(r.Context(), b.Protocol)
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true, "client": client})
}

// grabbed notes who asked for the film and tells /events listeners now.
func (s *server) grabbed(movieID int, r *http.Request) {
	s.Grabs.note(movieID, usage.ClientOf(r.Context()))
	kickDownloads()
}

func kickDownloads() {
	select {
	case downloads.kick <- struct{}{}:
	default:
	}
}

// movielibPush: POST /movielib/push {movieId | tmdb, title, magnet, indexer?}.
// Hands an add-on's swarm to movielib's swarm client, no indexer search.
// Answers {ok, movieId, client}. The magnet is never logged.
func (s *server) movielibPush(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	var b struct {
		MovieID int    `json:"movieId"`
		TMDB    int    `json:"tmdb"`
		Title   string `json:"title"`
		Magnet  string `json:"magnet"`
		Indexer string `json:"indexer"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&b); err != nil || (b.MovieID <= 0 && b.TMDB <= 0) {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "movieId or tmdb, title and magnet required"})
		return
	}
	if b.MovieID <= 0 {
		m, err := s.movielib.Ensure(r.Context(), b.TMDB)
		if err != nil {
			s.movielibErr(w, err)
			return
		}
		b.MovieID = m.ID
	}
	client, err := s.movielib.Push(r.Context(), b.MovieID, strings.TrimSpace(b.Title), strings.TrimSpace(b.Magnet), b.Indexer)
	if err != nil {
		s.movielibErr(w, err)
		return
	}
	s.grabbed(b.MovieID, r)
	s.Log.Info("movielib push", "movieId", b.MovieID)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true, "movieId": b.MovieID, "client": client})
}

// pathID reads a positive {movieId} from the path.
func pathID(w http.ResponseWriter, r *http.Request) (int, bool) {
	id, err := strconv.Atoi(r.PathValue("movieId"))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "movieId required"})
		return 0, false
	}
	return id, true
}

// movielibCancel: DELETE /movielib/queue/{movieId}. Takes the film's downloads
// out of the queue and the client, blocklisting them; a film Marquee added
// leaves movielib, any other is unmonitored. Answers {removed}.
func (s *server) movielibCancel(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	id, ok := pathID(w, r)
	if !ok {
		return
	}
	removed, err := s.movielib.Cancel(r.Context(), id)
	if err != nil {
		s.movielibErr(w, err)
		return
	}
	kickDownloads()
	s.Log.Info("movielib cancel", "movieId", id, "removed", removed)
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"removed": removed})
}

// movielibDropFiles: DELETE /movielib/files/{movieId}. Deletes the film's files
// (for a redownload); the film stays in movielib. Answers {deleted: n}.
func (s *server) movielibDropFiles(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	id, ok := pathID(w, r)
	if !ok {
		return
	}
	n, err := s.movielib.DeleteFiles(r.Context(), id)
	if err != nil {
		s.movielibErr(w, err)
		return
	}
	s.Log.Info("movielib files deleted", "movieId", id, "files", n)
	writeJSON(w, http.StatusOK, "no-store", map[string]int{"deleted": n})
}

// movielibMovie: GET /movielib/movie?tmdb=<id>. What movielib has for the film, with
// no search and without adding it. Answers {movieId (0 = not added), hasFile, monitored}.
func (s *server) movielibMovie(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	tmdb, err := strconv.Atoi(r.URL.Query().Get("tmdb"))
	if err != nil || tmdb <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "tmdb id required"})
		return
	}
	m, err := s.movielib.Find(r.Context(), tmdb)
	if err != nil {
		s.movielibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"movieId": m.ID, "hasFile": m.HasFile, "monitored": m.Monitored})
}

// movielibRemove: DELETE /movielib/movie/{movieId}. Drops a film a release search
// added and nobody picked from; files kept, no import exclusion.
func (s *server) movielibRemove(w http.ResponseWriter, r *http.Request) {
	if !s.movielib.Up() {
		s.notConfigured(w, "movielib")
		return
	}
	id, ok := pathID(w, r)
	if !ok {
		return
	}
	if err := s.movielib.Remove(r.Context(), id); err != nil {
		s.movielibErr(w, err)
		return
	}
	s.Log.Info("movielib movie removed", "movieId", id)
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
