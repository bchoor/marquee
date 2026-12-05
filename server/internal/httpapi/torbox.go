package httpapi

import (
	"net/http"
	"regexp"
	"strings"
)

var hashRE = regexp.MustCompile(`^[0-9a-f]{40}$`)

// torboxStatus: GET /torbox/status?hash=<h>,<h>. How far TorBox has got with
// each torrent the account holds; a hash it doesn't hold is left out.
func (s *server) torboxStatus(w http.ResponseWriter, r *http.Request) {
	if !s.TorBox.Up() {
		s.notConfigured(w, "torbox")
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
	st, err := s.TorBox.Statuses(r.Context(), hashes)
	if err != nil {
		s.Log.Warn("torbox status", "err", err)
		writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "torbox did not answer"})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"torrents": st})
}

// torboxCancel: POST /torbox/cancel?hash=<h>. Deletes that torrent from the
// TorBox account (the TV's "Stop download"); 404 when TorBox doesn't hold it.
func (s *server) torboxCancel(w http.ResponseWriter, r *http.Request) {
	if !s.TorBox.Up() {
		s.notConfigured(w, "torbox")
		return
	}
	h := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("hash")))
	if !hashRE.MatchString(h) {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "hash required"})
		return
	}
	found, err := s.TorBox.Cancel(r.Context(), h)
	if err != nil {
		s.Log.Warn("torbox cancel", "hash", h, "err", err)
		writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": "torbox refused"})
		return
	}
	if !found {
		writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": "not on torbox"})
		return
	}
	s.Log.Info("torbox: cancelled by the TV", "hash", h)
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"ok": true})
}
