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

	TMDBToken            string
	movielibURL, movielibKey string
	// sportlib: sports replay downloads (Bikram, 2026-12-07)
	sportlibURL, sportlibKey string
	// streammount: sports replays stream from feednet through it (Bikram, 2026-12-08). dlfileHost, when set,
	// replaces a literal private IP in an dlfile link (streammount refuses IPs, accepts names).
	streammountURL, streammountKey, streammountNZBHost string
	// showlib: TV episode downloads (Bikram, 2026-12-08)
	showlibURL, showlibKey string

	// clouddl: progress of "download first" sources (clouddl_API_KEY; clouddl_URL for a stand-in)
	clouddlURL, clouddlKey string

	// UIDir holds the admin web page (index.html + assets); empty or missing = no page.
	UIDir string

	// ScrubEnabled: keep and serve the scrub pictures the TVs hand in.
	ScrubEnabled bool

	// Plugins: "id=http://host:port,..." (docs/plugins.md); empty = no plugins.
	Plugins     string
	PluginToken string // sent to every plugin as X-Marquee-Plugin-Token
	// PluginFetchToken: bearer token for downloading wasm plugins from GitHub
	// (private release assets); sent to github.com hosts only.
	PluginFetchToken string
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
		Listen:           str("SERVER_LISTEN", ":8098"),
		Token:            str("SERVER_TOKEN", ""),
		Data:             str("SERVER_DATA", "/data"),
		Jellyfin:         server("JELLYFIN"),
		Emby:             server("EMBY"),
		TMDBToken:        str("TMDB_TOKEN", ""),
		movielibURL:        strings.TrimRight(str("movielib_URL", ""), "/"),
		movielibKey:        str("movielib_API_KEY", ""),
		sportlibURL:      strings.TrimRight(str("sportlib_URL", ""), "/"),
		sportlibKey:      str("sportlib_API_KEY", ""),
		streammountURL:      strings.TrimRight(str("streammount_URL", ""), "/"),
		streammountKey:      str("streammount_DOWNLOAD_KEY", ""),
		streammountNZBHost:  str("streammount_dlfile_HOST", ""),
		showlibURL:        strings.TrimRight(str("showlib_URL", ""), "/"),
		showlibKey:        str("showlib_API_KEY", ""),
		clouddlURL:        strings.TrimRight(str("clouddl_URL", "https://api.clouddl.app"), "/"),
		clouddlKey:        str("clouddl_API_KEY", ""),
		UIDir:            str("SERVER_UI", "/app/ui"),
		ScrubEnabled:     flag("SCRUB_ENABLED", true),
		Plugins:          str("MARQUEE_PLUGINS", ""),
		PluginToken:      str("MARQUEE_PLUGIN_TOKEN", ""),
		PluginFetchToken: str("MARQUEE_PLUGIN_FETCH_TOKEN", ""),
	}

	if len(errs) > 0 {
		return c, fmt.Errorf("invalid environment: %s", strings.Join(errs, "; "))
	}
	return c, nil
}
