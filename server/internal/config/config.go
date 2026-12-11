// Package config parses the environment.
package config

import (
	"fmt"
	"strconv"
	"strings"
)

// Version is the server version; the image build may override it with
// -ldflags "-X github.com/bchoor/marquee/server/internal/config.Version=...".
var Version = "0.1.0"

// tags arrive as vX.Y.Z; /server.json reports X.Y.Z.
func init() { Version = strings.TrimPrefix(Version, "v") }

// Server holds the URL and credentials of one media server.
type Server struct {
	URL, APIKey, UserID, PublicURL string
}

// Configured reports whether enough is set to talk to the server.
func (s Server) Configured() bool { return s.URL != "" && s.APIKey != "" }

// Config is the whole environment, parsed once at start.
type Config struct {
	Listen string
	Token  string
	Data   string

	Jellyfin, Emby Server

	TMDBToken string

	// UIDir holds the admin web page (index.html + assets); empty or missing = no page.
	UIDir string
	// DashboardHosts: extra names the admin page may be opened at without a login
	// (comma list, "*.example.net" allowed); addresses and .lan/.local names always work.
	DashboardHosts string

	// ScrubEnabled: keep and serve the scrub pictures the TVs hand in.
	ScrubEnabled bool

	// Extensions: "id=http://host:port,..." (docs/extensions.md); empty = no extensions.
	Extensions     string
	ExtensionToken string // sent to every extension as X-Marquee-Extension-Token
	// ExtensionFetchToken: bearer token for downloading wasm extensions from GitHub
	// (private release assets); sent to github.com hosts only.
	ExtensionFetchToken string
}

// Load parses the environment through getenv (os.Getenv in production).
func Load(getenv func(string) string) (Config, error) {
	var errs []string
	str := func(k, def string) string {
		if v := strings.TrimSpace(getenv(k)); v != "" {
			return v
		}
		return def
	}
	flag := func(k string, def bool) bool {
		v := strings.TrimSpace(getenv(k))
		if v == "" {
			return def
		}
		b, err := strconv.ParseBool(v)
		if err != nil {
			errs = append(errs, k+" must be true or false")
			return def
		}
		return b
	}
	server := func(prefix string) Server {
		s := Server{
			URL:    strings.TrimRight(str(prefix+"_URL", ""), "/"),
			APIKey: str(prefix+"_API_KEY", ""),
			UserID: str(prefix+"_USER_ID", ""),
		}
		s.PublicURL = strings.TrimRight(str(prefix+"_PUBLIC_URL", s.URL), "/")
		return s
	}

	c := Config{
		Listen:              str("SERVER_LISTEN", ":8098"),
		Token:               str("SERVER_TOKEN", ""),
		Data:                str("SERVER_DATA", "/data"),
		Jellyfin:            server("JELLYFIN"),
		Emby:                server("EMBY"),
		TMDBToken:           str("TMDB_TOKEN", ""),
		UIDir:               str("SERVER_UI", "/app/ui"),
		DashboardHosts:      str("SERVER_DASHBOARD_HOSTS", ""),
		ScrubEnabled:        flag("SCRUB_ENABLED", true),
		Extensions:          str("MARQUEE_EXTENSIONS", ""),
		ExtensionToken:      str("MARQUEE_EXTENSION_TOKEN", ""),
		ExtensionFetchToken: str("MARQUEE_EXTENSION_FETCH_TOKEN", ""),
	}

	if len(errs) > 0 {
		return c, fmt.Errorf("invalid environment: %s", strings.Join(errs, "; "))
	}
	return c, nil
}
