package httpapi

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/bchoor/marquee/server/internal/sportlib"
)

// Sports replay downloads through sportlib (Bikram, 2026-12-07). The TV names a
// SerioussportSync event (league prefix, day, name); sportlib finds its own
// event, searches the indexers, and imports the pick into the Sports library.

// sportlibEvent: GET /sportlib/event?league=f1&day=2026-11-29&name=Qatar+Grand+Prix
func (s *server) sportlibEvent(w http.ResponseWriter, r *http.Request) {
	if !s.sportlib.Up() {
		s.notConfigured(w, "sportlib")
		return
	}
	q := r.URL.Query()
	if q.Get("league") == "" || q.Get("day") == "" || q.Get("name") == "" {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "league, day and name required"})
		return
	}
	e, err := s.sportlib.Find(r.Context(), q.Get("league"), q.Get("day"), q.Get("name"))
	if err != nil {
		s.sportlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", eventJSON(r, s, e))
}

// sportlibGet: GET /sportlib/event/{eventId}, whether it has its file yet.
func (s *server) sportlibGet(w http.ResponseWriter, r *http.Request) {
	if !s.sportlib.Up() {
		s.notConfigured(w, "sportlib")
		return
	}
	id, ok := pathIDNamed(w, r, "eventId")
	if !ok {
		return
	}
	e, err := s.sportlib.Get(r.Context(), id)
	if err != nil {
		s.sportlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", eventJSON(r, s, e))
}

// sportlibReleases: GET /sportlib/releases?event=<id>, every indexer's releases, ranked, best marked.
func (s *server) sportlibReleases(w http.ResponseWriter, r *http.Request) {
	if !s.sportlib.Up() {
		s.notConfigured(w, "sportlib")
		return
	}
	id, err := strconv.Atoi(r.URL.Query().Get("event"))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "event id required"})
		return
	}
	rels, err := s.sportlib.Releases(r.Context(), id)
	if err != nil {
		s.sportlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"eventId": id, "releases": rels})
}

// sportlibGrab: POST /sportlib/grab {eventId, guid}.
func (s *server) sportlibGrab(w http.ResponseWriter, r *http.Request) {
	if !s.sportlib.Up() {
		s.notConfigured(w, "sportlib")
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
	if err := s.sportlib.Grab(r.Context(), b.EventID, b.GUID); err != nil {
		s.sportlibErr(w, err)
		return
	}
	s.Log.Info("sportlib grab", "eventId", b.EventID)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"ok": true})
}

// sportlibQueue: GET /sportlib/queue
func (s *server) sportlibQueue(w http.ResponseWriter, r *http.Request) {
	if !s.sportlib.Up() {
		s.notConfigured(w, "sportlib")
		return
	}
	q, err := s.sportlib.Queue(r.Context())
	if err != nil {
		s.sportlibErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"queue": q})
}

// sportlibCancel: DELETE /sportlib/queue/{eventId}
func (s *server) sportlibCancel(w http.ResponseWriter, r *http.Request) {
	if !s.sportlib.Up() {
		s.notConfigured(w, "sportlib")
		return
	}
	id, ok := pathIDNamed(w, r, "eventId")
	if !ok {
		return
	}
	gone, err := s.sportlib.Cancel(r.Context(), id)
	if err != nil {
		s.sportlibErr(w, err)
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

func (s *server) sportlibErr(w http.ResponseWriter, err error) {
	var se *sportlib.Error
	if errors.As(err, &se) {
		writeJSON(w, se.Status, "no-store", map[string]string{"error": se.Msg})
		return
	}
	s.Log.Warn("sportlib", "err", err)
	writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "sportlib failed"})
}

// eventJSON is an event as the app reads it; with its file, where that file is (the
// app finds the library's copy by that path). The season list carries no path, so
// the event itself is read for it.
func eventJSON(r *http.Request, s *server, e sportlib.Event) map[string]any {
	if e.HasFile && e.FilePath == "" {
		if full, err := s.sportlib.Get(r.Context(), e.ID); err == nil {
			e.FilePath = full.FilePath
		}
	}
	return map[string]any{"eventId": e.ID, "title": e.Title, "league": e.League, "hasFile": e.HasFile, "filePath": e.FilePath}
}
