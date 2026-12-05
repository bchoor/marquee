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
