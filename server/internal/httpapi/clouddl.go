package httpapi

import (
	"net/http"
	"regexp"
	"strings"
)

var hashRE = regexp.MustCompile(`^[0-9a-f]{40}$`)

// clouddlStatus: GET /clouddl/status?hash=<h>,<h>. How far clouddl has got with
// each swarm the account holds; a hash it doesn't hold is left out.
func (s *server) clouddlStatus(w http.ResponseWriter, r *http.Request) {
	if !s.clouddl.Up() {
		s.notConfigured(w, "clouddl")
		return
	}
	var hashes []string
	for _, h := range strings.Split(r.URL.Query().Get("hash"), ",") {
		if h = strings.ToLower(strings.TrimSpace(h)); hashRE.MatchString(h) && len(hashes) < 100 {
			hashes = append(hashes, h)
		}
	}
	if len(hashes) == 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "hash required"})
		return
	}
	st, err := s.clouddl.Statuses(r.Context(), hashes)
	if err != nil {
		s.Log.Warn("clouddl status", "err", err)
		writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "clouddl did not answer"})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"swarms": st})
}

// clouddlCancel: POST /clouddl/cancel?hash=<h>. Deletes that swarm from the
// clouddl account (the TV's "Stop download"); 404 when clouddl doesn't hold it.
func (s *server) clouddlCancel(w http.ResponseWriter, r *http.Request) {
	if !s.clouddl.Up() {
		s.notConfigured(w, "clouddl")
		return
	}
	h := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("hash")))
	if !hashRE.MatchString(h) {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "hash required"})
		return
	}
	found, err := s.clouddl.Cancel(r.Context(), h)
	if err != nil {
		s.Log.Warn("clouddl cancel", "hash", h, "err", err)
		writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "clouddl refused"})
		return
	}
	if !found {
		writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": "not on clouddl"})
		return
	}
	s.Log.Info("clouddl: cancelled by the TV", "hash", h)
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"ok": true})
}
