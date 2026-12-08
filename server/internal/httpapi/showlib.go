package httpapi

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/bchoor/marquee/server/internal/showlib"
)

// TV episode downloads through showlib (Bikram, 2026-12-08: "pick a release, like
// films"). The TV names an episode by its series' IMDb id, season and number;
// showlib finds the series (added unmonitored when it is new), lists the
// episode's releases from every indexer, and imports the pick into the TV library.

// showlibEpisode: GET /showlib/episode?imdb=tt..&season=N&episode=M (or tvdb=<id> in place of imdb).
// Answers {episodeId, seriesId, hasFile}.
func (s *server) showlibEpisode(w http.ResponseWriter, r *http.Request) {
	if !s.showlib.Up() {
		s.notConfigured(w, "showlib")
		return
	}
	q := r.URL.Query()
	season, err1 := strconv.Atoi(q.Get("season"))
	number, err2 := strconv.Atoi(q.Get("episode"))
	if (q.Get("imdb") == "" && q.Get("tvdb") == "") || err1 != nil || err2 != nil || season < 0 || number <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "imdb (or tvdb), season and episode required"})
		return
	}
	e, err := s.showlib.Find(r.Context(), q.Get("imdb"), q.Get("tvdb"), season, number)
	if err != nil {
		s.showlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", episodeJSON(e))
}

// showlibGet: GET /showlib/episode/{episodeId}, whether it has its file yet.
func (s *server) showlibGet(w http.ResponseWriter, r *http.Request) {
	if !s.showlib.Up() {
		s.notConfigured(w, "showlib")
		return
	}
	id, ok := pathIDNamed(w, r, "episodeId")
	if !ok {
		return
	}
	e, err := s.showlib.Get(r.Context(), id)
	if err != nil {
		s.showlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", episodeJSON(e))
}

func episodeJSON(e showlib.Episode) map[string]any {
	return map[string]any{"episodeId": e.ID, "seriesId": e.SeriesID, "title": e.Title, "hasFile": e.HasFile}
}

// showlibReleases: GET /showlib/releases?episodeId=<id>, every indexer's releases, ranked, best marked.
func (s *server) showlibReleases(w http.ResponseWriter, r *http.Request) {
	if !s.showlib.Up() {
		s.notConfigured(w, "showlib")
		return
	}
	id, err := strconv.Atoi(r.URL.Query().Get("episodeId"))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "episodeId required"})
		return
	}
	rels, err := s.showlib.Releases(r.Context(), id)
	if err != nil {
		s.showlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"episodeId": id, "releases": rels})
}

// showlibGrab: POST /showlib/grab {episodeId, guid, indexerId, protocol}.
func (s *server) showlibGrab(w http.ResponseWriter, r *http.Request) {
	if !s.showlib.Up() {
		s.notConfigured(w, "showlib")
		return
	}
	var b struct {
		EpisodeID int    `json:"episodeId"`
		GUID      string `json:"guid"`
		IndexerID int    `json:"indexerId"`
		Protocol  string `json:"protocol"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&b); err != nil || b.EpisodeID <= 0 || b.GUID == "" {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "episodeId, guid and indexerId required"})
		return
	}
	if err := s.showlib.Grab(r.Context(), b.EpisodeID, b.GUID, b.IndexerID); err != nil {
		s.showlibErr(w, err)
		return
	}
	s.Log.Info("showlib grab", "episodeId", b.EpisodeID, "indexerId", b.IndexerID, "protocol", b.Protocol)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true})
}

// showlibQueue: GET /showlib/queue
func (s *server) showlibQueue(w http.ResponseWriter, r *http.Request) {
	if !s.showlib.Up() {
		s.notConfigured(w, "showlib")
		return
	}
	q, err := s.showlib.Queue(r.Context())
	if err != nil {
		s.showlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"queue": q})
}

// showlibCancel: DELETE /showlib/queue/{episodeId}
func (s *server) showlibCancel(w http.ResponseWriter, r *http.Request) {
	if !s.showlib.Up() {
		s.notConfigured(w, "showlib")
		return
	}
	id, ok := pathIDNamed(w, r, "episodeId")
	if !ok {
		return
	}
	gone, err := s.showlib.Cancel(r.Context(), id)
	if err != nil {
		s.showlibErr(w, err)
		return
	}
	s.Log.Info("showlib cancel", "episodeId", id, "removed", gone)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true, "removed": gone})
}

func (s *server) showlibErr(w http.ResponseWriter, err error) {
	var se *showlib.Error
	if errors.As(err, &se) {
		writeJSON(w, se.Status, "no-store", map[string]string{"error": se.Msg})
		return
	}
	s.Log.Warn("showlib", "err", err)
	writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "showlib failed"})
}
