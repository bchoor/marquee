package httpapi

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/bchoor/marquee/server/internal/sportarr"
)

// Sports replay downloads through Sportarr (Bikram, 2026-12-07). The TV names a
// SerioussportSync event (league prefix, day, name); Sportarr finds its own
// event, searches the indexers, and imports the pick into the Sports library.

// sportarrEvent: GET /sportarr/event?league=f1&day=2026-11-29&name=Qatar+Grand+Prix
func (s *server) sportarrEvent(w http.ResponseWriter, r *http.Request) {
	if !s.Sportarr.Up() {
		s.notConfigured(w, "sportarr")
		return
	}
	q := r.URL.Query()
	if q.Get("league") == "" || q.Get("day") == "" || q.Get("name") == "" {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "league, day and name required"})
		return
	}
	e, err := s.Sportarr.Find(r.Context(), q.Get("league"), q.Get("day"), q.Get("name"))
	if err != nil {
		s.sportarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", eventJSON(r, s, e))
}

// sportarrGet: GET /sportarr/event/{eventId}, whether it has its file yet.
func (s *server) sportarrGet(w http.ResponseWriter, r *http.Request) {
	if !s.Sportarr.Up() {
		s.notConfigured(w, "sportarr")
		return
	}
	id, ok := pathIDNamed(w, r, "eventId")
	if !ok {
		return
	}
	e, err := s.Sportarr.Get(r.Context(), id)
	if err != nil {
		s.sportarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", eventJSON(r, s, e))
}

// sportarrReleases: GET /sportarr/releases?event=<id>, every indexer's releases, ranked, best marked.
func (s *server) sportarrReleases(w http.ResponseWriter, r *http.Request) {
	if !s.Sportarr.Up() {
		s.notConfigured(w, "sportarr")
		return
	}
	id, err := strconv.Atoi(r.URL.Query().Get("event"))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "event id required"})
		return
	}
	rels, err := s.Sportarr.Releases(r.Context(), id)
	if err != nil {
		s.sportarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"eventId": id, "releases": rels})
}

// sportarrGrab: POST /sportarr/grab {eventId, guid}.
func (s *server) sportarrGrab(w http.ResponseWriter, r *http.Request) {
	if !s.Sportarr.Up() {
		s.notConfigured(w, "sportarr")
		return
	}
	var b struct {
		EventID int    `json:"eventId"`
		GUID    string `json:"guid"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&b); err != nil || b.EventID <= 0 || b.GUID == "" {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "eventId and guid required"})
		return
	}
	if err := s.Sportarr.Grab(r.Context(), b.EventID, b.GUID); err != nil {
		s.sportarrErr(w, err)
		return
	}
	s.Log.Info("sportarr grab", "eventId", b.EventID)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true})
}

// sportarrQueue: GET /sportarr/queue
func (s *server) sportarrQueue(w http.ResponseWriter, r *http.Request) {
	if !s.Sportarr.Up() {
		s.notConfigured(w, "sportarr")
		return
	}
	q, err := s.Sportarr.Queue(r.Context())
	if err != nil {
		s.sportarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"queue": q})
}

// sportarrCancel: DELETE /sportarr/queue/{eventId}
func (s *server) sportarrCancel(w http.ResponseWriter, r *http.Request) {
	if !s.Sportarr.Up() {
		s.notConfigured(w, "sportarr")
		return
	}
	id, ok := pathIDNamed(w, r, "eventId")
	if !ok {
		return
	}
	gone, err := s.Sportarr.Cancel(r.Context(), id)
	if err != nil {
		s.sportarrErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true, "removed": gone})
}

func pathIDNamed(w http.ResponseWriter, r *http.Request, name string) (int, bool) {
	id, err := strconv.Atoi(r.PathValue(name))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": name + " required"})
		return 0, false
	}
	return id, true
}

func (s *server) sportarrErr(w http.ResponseWriter, err error) {
	var se *sportarr.Error
	if errors.As(err, &se) {
		writeJSON(w, se.Status, "no-store", map[string]string{"error": se.Msg})
		return
	}
	s.Log.Warn("sportarr", "err", err)
	writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "Sportarr failed"})
}

// eventJSON is an event as the app reads it; with its file, where that file is (the
// app finds the library's copy by that path). The season list carries no path, so
// the event itself is read for it.
func eventJSON(r *http.Request, s *server, e sportarr.Event) map[string]any {
	if e.HasFile && e.FilePath == "" {
		if full, err := s.Sportarr.Get(r.Context(), e.ID); err == nil {
			e.FilePath = full.FilePath
		}
	}
	return map[string]any{"eventId": e.ID, "title": e.Title, "league": e.League, "hasFile": e.HasFile, "filePath": e.FilePath}
}
