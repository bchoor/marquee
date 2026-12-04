package httpapi

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"

	"github.com/bchoor/marquee/server/internal/prefs"
)

// prefsGet serves GET /prefs?profile=: the profile's preferences and the
// household's (profile ""), as {"prefs":[{profile,key,value,at}]}. The body is
// the JSON SQLite built, sent as it is.
func (s *server) prefsGet(w http.ResponseWriter, r *http.Request) {
	if s.Prefs == nil {
		writeJSON(w, http.StatusServiceUnavailable, "no-store", map[string]string{"error": "no database"})
		return
	}
	b, err := s.Prefs.JSON(r.Context(), r.URL.Query().Get("profile"))
	if err != nil {
		s.Log.Error("prefs: read", "err", err)
		writeJSON(w, http.StatusInternalServerError, "no-store", map[string]string{"error": "read failed"})
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(b)
}

// prefsPut serves PUT /prefs?profile=: one key's change, {"key","value","at","deleted"}.
// Profile "" is the household. 204 when kept, 409 when the server holds a newer one.
func (s *server) prefsPut(w http.ResponseWriter, r *http.Request) {
	if s.Prefs == nil {
		writeJSON(w, http.StatusServiceUnavailable, "no-store", map[string]string{"error": "no database"})
		return
	}
	var in struct {
		Key     string          `json:"key"`
		Value   json.RawMessage `json:"value"`
		At      int64           `json:"at"`
		Deleted bool            `json:"deleted"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 32<<10)).Decode(&in); err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad body"})
		return
	}
	switch err := s.Prefs.Put(r.Context(), r.URL.Query().Get("profile"), in.Key, in.Value, in.At, in.Deleted); {
	case err == nil:
		w.WriteHeader(http.StatusNoContent)
	case errors.Is(err, prefs.ErrOlder):
		writeJSON(w, http.StatusConflict, "no-store", map[string]string{"error": err.Error()})
	case errors.Is(err, prefs.ErrBad):
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
	default:
		s.Log.Error("prefs: write", "err", err)
		writeJSON(w, http.StatusInternalServerError, "no-store", map[string]string{"error": "write failed"})
	}
}
