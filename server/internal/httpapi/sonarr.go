package httpapi

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/bchoor/marquee/server/internal/sonarr"
)

// TV episode downloads through Sonarr (Bikram, 2026-12-08: "pick a release, like
// films"). The TV names an episode by its series' IMDb id, season and number;
// Sonarr finds the series (added unmonitored when it is new), lists the
// episode's releases from every indexer, and imports the pick into the TV library.

// sonarrEpisode: GET /sonarr/episode?imdb=tt..&season=N&episode=M (or tvdb=<id> in place of imdb).
// Answers {episodeId, seriesId, hasFile}.
func (s *server) sonarrEpisode(w http.ResponseWriter, r *http.Request) {
	if !s.Sonarr.Up() {
		s.notConfigured(w, "sonarr")
		return
	}
	q := r.URL.Query()
	season, err1 := strconv.Atoi(q.Get("season"))
	number, err2 := strconv.Atoi(q.Get("episode"))
	if (q.Get("imdb") == "" && q.Get("tvdb") == "") || err1 != nil || err2 != nil || season < 0 || number <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "imdb (or tvdb), season and episode required"})
		return
	}
	e, err := s.Sonarr.Find(r.Context(), q.Get("imdb"), q.Get("tvdb"), season, number)
	if err != nil {
		s.sonarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", episodeJSON(e))
}

// sonarrGet: GET /sonarr/episode/{episodeId}, whether it has its file yet.
func (s *server) sonarrGet(w http.ResponseWriter, r *http.Request) {
	if !s.Sonarr.Up() {
		s.notConfigured(w, "sonarr")
		return
	}
	id, ok := pathIDNamed(w, r, "episodeId")
	if !ok {
		return
	}
	e, err := s.Sonarr.Get(r.Context(), id)
	if err != nil {
		s.sonarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", episodeJSON(e))
}

func episodeJSON(e sonarr.Episode) map[string]any {
	return map[string]any{"episodeId": e.ID, "seriesId": e.SeriesID, "title": e.Title, "hasFile": e.HasFile}
}

// sonarrReleases: GET /sonarr/releases?episodeId=<id>, every indexer's releases, ranked, best marked.
func (s *server) sonarrReleases(w http.ResponseWriter, r *http.Request) {
	if !s.Sonarr.Up() {
		s.notConfigured(w, "sonarr")
		return
	}
	id, err := strconv.Atoi(r.URL.Query().Get("episodeId"))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "episodeId required"})
		return
	}
	rels, err := s.Sonarr.Releases(r.Context(), id)
	if err != nil {
		s.sonarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"episodeId": id, "releases": rels})
}

// sonarrGrab: POST /sonarr/grab {episodeId, guid, indexerId, protocol}.
func (s *server) sonarrGrab(w http.ResponseWriter, r *http.Request) {
	if !s.Sonarr.Up() {
		s.notConfigured(w, "sonarr")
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
	if err := s.Sonarr.Grab(r.Context(), b.EpisodeID, b.GUID, b.IndexerID); err != nil {
		s.sonarrErr(w, err)
		return
	}
	s.Log.Info("sonarr grab", "episodeId", b.EpisodeID, "indexerId", b.IndexerID, "protocol", b.Protocol)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true})
}

// sonarrQueue: GET /sonarr/queue
func (s *server) sonarrQueue(w http.ResponseWriter, r *http.Request) {
	if !s.Sonarr.Up() {
		s.notConfigured(w, "sonarr")
		return
	}
	q, err := s.Sonarr.Queue(r.Context())
	if err != nil {
		s.sonarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"queue": q})
}

// sonarrCancel: DELETE /sonarr/queue/{episodeId}
func (s *server) sonarrCancel(w http.ResponseWriter, r *http.Request) {
	if !s.Sonarr.Up() {
		s.notConfigured(w, "sonarr")
		return
	}
	id, ok := pathIDNamed(w, r, "episodeId")
	if !ok {
		return
	}
	gone, err := s.Sonarr.Cancel(r.Context(), id)
	if err != nil {
		s.sonarrErr(w, err)
		return
	}
	s.Log.Info("sonarr cancel", "episodeId", id, "removed", gone)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true, "removed": gone})
}

func (s *server) sonarrErr(w http.ResponseWriter, err error) {
	var se *sonarr.Error
	if errors.As(err, &se) {
		writeJSON(w, se.Status, "no-store", map[string]string{"error": se.Msg})
		return
	}
	s.Log.Warn("sonarr", "err", err)
	writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "Sonarr failed"})
}
