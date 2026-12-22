// Package httpapi is the HTTP surface: router, auth, CORS and the plain
// routes (/healthz, /server.json).
package httpapi

import (
	"crypto/subtle"
	_ "embed"
	"encoding/json"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"regexp"
	"strings"

	"github.com/bchoor/marquee/server/internal/config"
	"github.com/bchoor/marquee/server/internal/extensions"
	"github.com/bchoor/marquee/server/internal/mediaserver"
	"github.com/bchoor/marquee/server/internal/meta"
	"github.com/bchoor/marquee/server/internal/prefs"
	"github.com/bchoor/marquee/server/internal/settings"
	"github.com/bchoor/marquee/server/internal/shared"
	"github.com/bchoor/marquee/server/internal/tvs"
	"github.com/bchoor/marquee/server/internal/usage"
)

// Scrubber is the seam between this package and internal/scrub, which keeps and serves
// the scrub pictures the TVs make and hand in. The server makes none itself.
// While Options.Scrub is nil the /scrub routes answer 404 and /server.json reports scrub
// as false. httpapi validates fileKey (see fileKeyRE) before calling; the implementation
// owns status codes, headers and bodies.
type Scrubber interface {
	// ServeBIF handles GET /scrub/{fileKey}.bif: 200 with the stored set, or 404.
	ServeBIF(w http.ResponseWriter, r *http.Request, fileKey string)
	// ServeStatus handles GET /scrub/{fileKey}.json: whether a set is stored.
	ServeStatus(w http.ResponseWriter, r *http.Request, fileKey string)
	// ServePut handles PUT /scrub/{fileKey}.bif: a client hands in the pictures it made itself.
	ServePut(w http.ResponseWriter, r *http.Request, key string)
	// ServePartPut handles PUT /scrub/{fileKey}.part.bif: the pictures a client has made so far.
	ServePartPut(w http.ResponseWriter, r *http.Request, key string)
	// ServePart handles GET /scrub/{fileKey}.part.bif: the pictures made so far, or 404.
	ServePart(w http.ResponseWriter, r *http.Request, key string)
	// ServeTimes handles GET /scrub/{fileKey}.times and .part.times: the real time of each picture's keyframe, or 404.
	ServeTimes(w http.ResponseWriter, r *http.Request, fileKey string, part bool)
	// ServeTimesPut handles PUT /scrub/{fileKey}.times and .part.times: the same, handed in beside the pictures.
	ServeTimesPut(w http.ResponseWriter, r *http.Request, fileKey string, part bool)
	// ServeCancel handles DELETE /scrub/{fileKey}, which older clients still send: 200, nothing to do.
	ServeCancel(w http.ResponseWriter, r *http.Request, fileKey string)
	// Sets and Clear serve the admin page's Scrub pictures.
	Sets() ScrubReport
	Clear() int
}

// Options wires the server.
type Options struct {
	Config config.Config
	Log    *slog.Logger
	Scrub  Scrubber // nil when SCRUB_ENABLED is false

	// Each of these is nil when its integration is not configured; its routes
	// then answer 404 and /server.json reports the feature as false.
	Library *mediaserver.Library // Jellyfin and/or Emby
	TMDB    *meta.TMDB

	Settings *settings.Store // values set on the admin page
	TVs      *tvs.Book

	Extensions *extensions.Host // always set; with no extensions every route answers 404

	Shared *shared.Store // what the TVs share: Trakt app keys and profiles, DOWN marks
	Prefs  *prefs.Store  // favourites, recents and settings per profile (SQLite); nil answers 503
}

var fileKeyRE = regexp.MustCompile(`^(bt|fn|jf|em)-[A-Za-z0-9_-]{1,96}$`)

type server struct {
	Options
	pairs *pairBook
}

// New returns the complete handler: CORS, then auth, then the routes.
func New(o Options) http.Handler {
	if o.Log == nil {
		o.Log = slog.Default()
	}
	s := &server{Options: o, pairs: newPairBook()}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", s.healthz)
	mux.HandleFunc("GET /icon.png", iconPNG)
	mux.HandleFunc("GET /server.json", s.serverDoc)
	mux.HandleFunc("GET /scrub/{name}", s.scrub)
	mux.HandleFunc("DELETE /scrub/{name}", s.scrubCancel)
	mux.HandleFunc("PUT /scrub/{name}", s.scrubPut)
	mux.HandleFunc("GET /tmdb/3/{path...}", s.tmdb)
	mux.HandleFunc("GET /search/people", s.searchPeople)
	mux.HandleFunc("GET /events", s.events)
	mux.HandleFunc("GET /{$}", s.uiFile)
	mux.HandleFunc("GET /ui/{path...}", s.uiFile)
	mux.HandleFunc("GET /assets/{path...}", s.uiFile)

	mux.HandleFunc("GET /household", s.household)
	mux.HandleFunc("PUT /household", s.householdPut)
	mux.HandleFunc("GET /dead-sources", s.deadSources)
	mux.HandleFunc("POST /dead-sources", s.deadSourcesAdd)
	mux.HandleFunc("GET /prefs", s.prefsGet)
	mux.HandleFunc("PUT /prefs", s.prefsPut)

	mux.HandleFunc("GET /extensions", s.extensionList)
	mux.HandleFunc("GET /downloads", s.downloadQueue)
	mux.HandleFunc("GET /downloads/extensions", s.downloadExtensions)
	mux.HandleFunc("/extensions/{id}/{op}", s.extensionCall)
	mux.HandleFunc("/extensions/{id}/{op}/{rest...}", s.extensionCall)

	mux.HandleFunc("GET /usage", s.usage)
	mux.HandleFunc("GET /admin/overview", s.adminOverview)
	mux.HandleFunc("GET /admin/scrub", s.adminScrub)
	mux.HandleFunc("DELETE /admin/scrub", s.adminScrubClear)
	mux.HandleFunc("POST /pair/start", s.pairStart)
	mux.HandleFunc("GET /pair/poll", s.pairPoll)
	mux.HandleFunc("GET /admin/pair", s.adminPairList)
	mux.HandleFunc("POST /admin/pair/{code}/approve", s.adminPairApprove)
	mux.HandleFunc("POST /admin/pair/{code}/deny", s.adminPairDeny)
	mux.HandleFunc("GET /admin/profiles", s.adminProfiles)
	mux.HandleFunc("GET /admin/tvs", s.adminTVs)
	mux.HandleFunc("DELETE /admin/tvs/{name}", s.adminTVForget)
	mux.HandleFunc("GET /admin/settings", s.adminSettings)
	mux.HandleFunc("PUT /admin/settings/{id}", s.adminSave)
	mux.HandleFunc("POST /admin/settings/{id}/test", s.adminTest)
	mux.HandleFunc("GET /admin/extensions", s.adminExtensions)
	mux.HandleFunc("GET /admin/extensions/views", s.adminExtensionViews)
	mux.HandleFunc("GET /admin/extensions/{id}/views/{view}", s.adminExtensionView)
	mux.HandleFunc("GET /admin/extensions/catalogs", s.adminExtensionCatalogs)
	mux.HandleFunc("PUT /admin/extensions/catalogs", s.adminExtensionCatalogsSet)
	mux.HandleFunc("GET /admin/extensions/browse", s.adminExtensionBrowse)
	mux.HandleFunc("POST /admin/extensions/http", s.adminExtensionAddHTTP)
	mux.HandleFunc("POST /admin/extensions/{id}/test", s.adminExtensionTest)
	mux.HandleFunc("GET /admin/extensions/{id}/settings", s.adminExtensionSettings)
	mux.HandleFunc("PUT /admin/extensions/{id}/settings", s.adminExtensionSettingsSet)
	mux.HandleFunc("POST /admin/extensions/check", s.adminExtensionCheck)
	mux.HandleFunc("POST /admin/extensions/install", s.adminExtensionInstall)
	mux.HandleFunc("POST /admin/extensions/{id}/check", s.adminExtensionUpdateCheck)
	mux.HandleFunc("POST /admin/extensions/{id}/rollback", s.adminExtensionRollback)
	mux.HandleFunc("PUT /admin/extensions/{id}/enabled", s.adminExtensionEnabled)
	mux.HandleFunc("DELETE /admin/extensions/{id}", s.adminExtensionRemove)
	mux.HandleFunc("GET /admin/extensions/{id}/secrets", s.adminExtensionSecrets)
	mux.HandleFunc("PUT /admin/extensions/{id}/secrets/{name}", s.adminExtensionSecretSet)

	return cors(s.auth(noSandboxed(s.named(legacyPaths(s, mux)))))
}

// named puts the request's client name (X-Marquee-Client, else its address)
// into the context, so third-party calls made for it are counted against it,
// and notes a TV as seen.
func (s *server) named(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		name := usage.Name(r)
		if tvs.IsTV(r, name) {
			s.TVs.Seen(r, name, usage.Address(r))
		}
		next.ServeHTTP(w, r.WithContext(usage.WithClient(r.Context(), name)))
	})
}

// usage serves today's and yesterday's third-party call counts.
func (s *server) usage(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, "no-store", usage.Default().Report())
}

// icon is the app icon (Marquee's ticket), for the Unraid template's Icon URL.
//
//go:embed icon.png
var icon []byte

func iconPNG(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "public, max-age=86400")
	_, _ = w.Write(icon)
}

func (s *server) healthz(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	_, _ = w.Write([]byte("ok"))
}

func (s *server) notConfigured(w http.ResponseWriter, what string) {
	writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": what + " not configured"})
}

// serverDoc serves the capability document. A feature is true only when it is both
// configured and implemented in this build; "configured" shows what the
// environment holds, so a gap between the two is visible while later steps land.
func (s *server) serverDoc(w http.ResponseWriter, _ *http.Request) {
	c := s.Config
	scrubOn := c.ScrubEnabled && s.Scrub != nil

	doc := map[string]any{
		"name":    "marquee-server",
		"version": config.Version,
		"api":     1,
		"features": map[string]bool{
			"scrub":  scrubOn,
			"tmdb":   s.TMDB.Up(),
			"events": true,
			"ui":     s.uiReady(),
		},
		"configured": map[string]bool{
			"jellyfin": c.Jellyfin.Configured(),
			"emby":     c.Emby.Configured(),
			"tmdb":     c.TMDBToken != "",
		},
	}
	writeJSON(w, http.StatusOK, "public, max-age=60", doc)
}

func (s *server) tmdb(w http.ResponseWriter, r *http.Request) {
	if s.TMDB == nil {
		s.notConfigured(w, "tmdb")
		return
	}
	s.TMDB.Serve(w, r, r.PathValue("path"))
}

// searchPeople is person search (meta/people.go): rows of a person's work,
// each title marked when the library holds it.
func (s *server) searchPeople(w http.ResponseWriter, r *http.Request) {
	if s.TMDB == nil {
		s.notConfigured(w, "tmdb")
		return
	}
	var has meta.LibraryCheck
	if s.Library != nil {
		has = s.Library.Has
	}
	s.TMDB.ServePeople(w, r, has)
}

func (s *server) scrubCancel(w http.ResponseWriter, r *http.Request) {
	if s.Scrub == nil || !s.Config.ScrubEnabled {
		http.NotFound(w, r)
		return
	}
	key := r.PathValue("name")
	if !fileKeyRE.MatchString(key) {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad fileKey"})
		return
	}
	s.Scrub.ServeCancel(w, r, key)
}

func (s *server) scrubPut(w http.ResponseWriter, r *http.Request) {
	if s.Scrub == nil || !s.Config.ScrubEnabled {
		http.NotFound(w, r)
		return
	}
	name := r.PathValue("name")
	if k, p, ok := timesName(name); ok {
		if !fileKeyRE.MatchString(k) {
			writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad fileKey"})
			return
		}
		s.Scrub.ServeTimesPut(w, r, k, p)
		return
	}
	key, part := strings.CutSuffix(name, ".part.bif")
	if !part {
		key = strings.TrimSuffix(name, ".bif")
		if key == name {
			http.NotFound(w, r)
			return
		}
	}
	if !fileKeyRE.MatchString(key) {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad fileKey"})
		return
	}
	if part {
		s.Scrub.ServePartPut(w, r, key)
	} else {
		s.Scrub.ServePut(w, r, key)
	}
}

func (s *server) scrub(w http.ResponseWriter, r *http.Request) {
	if s.Scrub == nil || !s.Config.ScrubEnabled {
		http.NotFound(w, r)
		return
	}
	name := r.PathValue("name")
	if k, p, ok := timesName(name); ok {
		if !fileKeyRE.MatchString(k) {
			writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad fileKey"})
			return
		}
		s.Scrub.ServeTimes(w, r, k, p)
		return
	}
	var key string
	var bif, part bool
	switch {
	case strings.HasSuffix(name, ".part.bif"):
		key, part = strings.TrimSuffix(name, ".part.bif"), true
	case strings.HasSuffix(name, ".bif"):
		key, bif = strings.TrimSuffix(name, ".bif"), true
	case strings.HasSuffix(name, ".json"):
		key = strings.TrimSuffix(name, ".json")
	default:
		http.NotFound(w, r)
		return
	}
	if !fileKeyRE.MatchString(key) {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad fileKey"})
		return
	}
	if part {
		s.Scrub.ServePart(w, r, key)
	} else if bif {
		s.Scrub.ServeBIF(w, r, key)
	} else {
		s.Scrub.ServeStatus(w, r, key)
	}
}

// timesName splits "<fileKey>.times" / "<fileKey>.part.times" (the keyframe times beside a set's pictures).
func timesName(name string) (key string, part, ok bool) {
	if k, found := strings.CutSuffix(name, ".part.times"); found {
		return k, true, true
	}
	k, found := strings.CutSuffix(name, ".times")
	return k, false, found
}

func writeJSON(w http.ResponseWriter, status int, cache string, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", cache)
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

// cors answers browsers from other sites only on the Stremio add-on routes
// (/extensions/{id}/stremio/...), which Stremio's web app calls from its own origin.
// Everything else is for the TV app and the admin page (same origin), so a page
// from another site gets no CORS answer and cannot read the server's replies.
func cors(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !stremioPath(r.URL.Path) {
			if r.Method == http.MethodOptions {
				w.WriteHeader(http.StatusNoContent)
				return
			}
			next.ServeHTTP(w, r)
			return
		}
		h := w.Header()
		h.Set("Access-Control-Allow-Origin", "*")
		if r.Method == http.MethodOptions {
			h.Set("Access-Control-Allow-Methods", "GET, OPTIONS")
			h.Set("Access-Control-Allow-Headers", "Content-Type")
			h.Set("Access-Control-Max-Age", "86400")
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

// stremioPath: /extensions/{id}/stremio/..., also behind a /k/<token>/ prefix.
func stremioPath(p string) bool {
	p = stripKey(p)
	rest, ok := strings.CutPrefix(p, "/extensions/")
	if !ok {
		return false
	}
	_, op, _ := strings.Cut(rest, "/")
	return op == "stremio" || strings.HasPrefix(op, "stremio/")
}

// stripKey drops a /k/<token> prefix from a path (the token itself is checked in auth).
func stripKey(p string) string {
	if rest, ok := strings.CutPrefix(p, "/k/"); ok {
		if _, after, found := strings.Cut(rest, "/"); found {
			return "/" + after
		}
	}
	return p
}

// noSandboxed refuses calls from an opaque origin ("Origin: null") everywhere but
// /extensions/...: extension pages are served sandboxed, so an extension's page can
// call its extension but cannot read the household keys, prefs or admin routes,
// even when it can see the token in its own /k/ URL.
func noSandboxed(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Origin") == "null" && !strings.HasPrefix(stripKey(r.URL.Path), "/extensions/") {
			writeJSON(w, http.StatusForbidden, "no-store", map[string]string{"error": "sandboxed pages may call only extensions"})
			return
		}
		next.ServeHTTP(w, r)
	})
}

// auth enforces the server token: "Authorization: Bearer <t>" or a "/k/<t>/" path
// prefix, which is stripped before routing. /healthz, /icon.png and the admin page's
// own files are always open. main always sets a token (SERVER_TOKEN or the one it
// keeps in the data folder), so the API is never open.
func (s *server) auth(next http.Handler) http.Handler {
	token := s.Config.Token
	if token == "" {
		return next
	}
	ok := func(got string) bool {
		return subtle.ConstantTimeCompare([]byte(got), []byte(token)) == 1
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/healthz" || r.URL.Path == "/icon.png" || r.URL.Path == "/pair/start" || r.URL.Path == "/pair/poll" || uiPath(r.URL.Path) {
			next.ServeHTTP(w, r)
			return
		}
		if s.dashboardCall(r) {
			// An extension's own settings page needs the key in its address (its calls
			// carry no header), so hand the browser to that address.
			if strings.HasSuffix(r.URL.Path, "/settings/page") && strings.HasPrefix(r.URL.Path, "/extensions/") {
				http.Redirect(w, r, "/k/"+url.PathEscape(token)+r.URL.Path, http.StatusFound)
				return
			}
			next.ServeHTTP(w, r)
			return
		}
		if rest, found := strings.CutPrefix(r.URL.Path, "/k/"); found {
			t, path, _ := strings.Cut(rest, "/")
			if !ok(t) {
				unauthorized(w)
				return
			}
			r2 := r.Clone(r.Context())
			r2.URL.Path = "/" + path
			r2.URL.RawPath = ""
			next.ServeHTTP(w, r2)
			return
		}
		if b, found := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer "); found && ok(b) {
			next.ServeHTTP(w, r)
			return
		}
		unauthorized(w)
	})
}

// dashboardCall: the admin page opens with no login. A browser tells the server a
// call comes from a page of the server's own address (Sec-Fetch-Site), and the Host
// must be a home-network name, so a web page that points its own name at the server
// (DNS rebinding) is not taken for the dashboard. Only the routes the page uses open
// this way; the TV routes (household, prefs, scrub, add-on streams) still need the token.
func (s *server) dashboardCall(r *http.Request) bool {
	if r.Header.Get("Sec-Fetch-Site") != "same-origin" || !s.homeHost(r.Host) {
		return false
	}
	p := r.URL.Path
	for _, pre := range []string{"/admin/", "/downloads", "/search/people", "/tmdb/3/", "/events", "/healthz"} {
		if p == pre || strings.HasPrefix(p, pre) {
			return true
		}
	}
	if rest, ok := strings.CutPrefix(p, "/extensions/"); ok {
		_, op, _ := strings.Cut(rest, "/")
		return op == "settings/page" || op == "settings/profile-map" || strings.HasPrefix(op, "download/")
	}
	return false
}

// homeHost: an address, localhost, a name with no dot, a .local/.lan/.home.arpa/.internal
// name, or a name from SERVER_DASHBOARD_HOSTS (comma list; "*.example.lan" matches any prefix).
func (s *server) homeHost(host string) bool {
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.ToLower(strings.Trim(host, "[]"))
	if host == "" {
		return false
	}
	if _, err := netip.ParseAddr(host); err == nil || host == "localhost" || !strings.Contains(host, ".") {
		return true
	}
	for _, suf := range []string{".local", ".lan", ".home.arpa", ".internal"} {
		if strings.HasSuffix(host, suf) {
			return true
		}
	}
	for _, h := range strings.Split(strings.ToLower(s.Config.DashboardHosts), ",") {
		h = strings.TrimSpace(h)
		if h == "" {
			continue
		}
		if suf, ok := strings.CutPrefix(h, "*"); ok && strings.HasSuffix(host, suf) || h == host {
			return true
		}
	}
	return false
}

func unauthorized(w http.ResponseWriter) {
	writeJSON(w, http.StatusUnauthorized, "no-store", map[string]string{"error": "token"})
}
