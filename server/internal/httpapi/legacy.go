package httpapi

import (
	"net/http"
	"strings"
)

// Before extensions were called extensions they were called plugins, and the
// TV app asked for /plugins, /admin/plugins and /downloads/plugins. TVs that
// are not updated yet still do, so for this release those paths answer as the
// new ones do. Two answers also carry the old key the old app reads.
func legacyPaths(s *server, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p := r.URL.Path
		switch {
		case p == "/plugins" && r.Method == http.MethodGet:
			writeJSON(w, http.StatusOK, "no-store", map[string]any{"api": 1, "plugins": s.Extensions.List()})
			return
		case p == "/downloads/plugins" && r.Method == http.MethodGet:
			writeJSON(w, http.StatusOK, "no-store", s.Extensions.DownloadExtensions())
			return
		case strings.HasPrefix(p, "/plugins/"):
			r.URL.Path = "/extensions/" + strings.TrimPrefix(p, "/plugins/")
		case strings.HasPrefix(p, "/admin/plugins"):
			r.URL.Path = "/admin/extensions" + strings.TrimPrefix(p, "/admin/plugins")
		}
		if r.URL.RawPath != "" {
			r.URL.RawPath = ""
		}
		next.ServeHTTP(w, r)
	})
}
