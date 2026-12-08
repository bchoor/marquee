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
	RadarrURL, RadarrKey string
	// Sportarr: sports replay downloads (Bikram, 2026-12-07)
	SportarrURL, SportarrKey string
	// AltMount: sports replays stream from usenet through it (Bikram, 2026-12-08). NZBHost, when set,
	// replaces a literal private IP in an NZB link (AltMount refuses IPs, accepts names).
	AltMountURL, AltMountKey, AltMountNZBHost string
	// Sonarr: TV episode downloads (Bikram, 2026-12-08)
	SonarrURL, SonarrKey string

	// TorBox: progress of "download first" sources (TORBOX_API_KEY; TORBOX_URL for a stand-in)
	TorBoxURL, TorBoxKey string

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
		RadarrURL:        strings.TrimRight(str("RADARR_URL", ""), "/"),
		RadarrKey:        str("RADARR_API_KEY", ""),
		SportarrURL:      strings.TrimRight(str("SPORTARR_URL", ""), "/"),
		SportarrKey:      str("SPORTARR_API_KEY", ""),
		AltMountURL:      strings.TrimRight(str("ALTMOUNT_URL", ""), "/"),
		AltMountKey:      str("ALTMOUNT_DOWNLOAD_KEY", ""),
		AltMountNZBHost:  str("ALTMOUNT_NZB_HOST", ""),
		SonarrURL:        strings.TrimRight(str("SONARR_URL", ""), "/"),
		SonarrKey:        str("SONARR_API_KEY", ""),
		TorBoxURL:        strings.TrimRight(str("TORBOX_URL", "https://api.torbox.app"), "/"),
		TorBoxKey:        str("TORBOX_API_KEY", ""),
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
