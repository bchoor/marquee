// Command marquee-server is the HTTP server the Marquee TV app talks to.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/bchoor/marquee/server/internal/config"
	"github.com/bchoor/marquee/server/internal/httpapi"
	"github.com/bchoor/marquee/server/internal/mediaserver"
	"github.com/bchoor/marquee/server/internal/meta"
	"github.com/bchoor/marquee/server/internal/plugins"
	"github.com/bchoor/marquee/server/internal/prefs"
	"github.com/bchoor/marquee/server/internal/movielib"
	"github.com/bchoor/marquee/server/internal/scrub"
	"github.com/bchoor/marquee/server/internal/settings"
	"github.com/bchoor/marquee/server/internal/shared"
	"github.com/bchoor/marquee/server/internal/showlib"
	"github.com/bchoor/marquee/server/internal/sportlib"
	"github.com/bchoor/marquee/server/internal/clouddl"
	"github.com/bchoor/marquee/server/internal/tvs"
	"github.com/bchoor/marquee/server/internal/usage"
)

func main() {
	log := slog.New(slog.NewTextHandler(os.Stderr, nil))

	dataDir := os.Getenv("SERVER_DATA")
	if dataDir == "" {
		dataDir = "/data"
	}
	st := settings.Open(dataDir, os.Getenv) // values set on the admin page win over the environment
	cfg, err := config.Load(st.Getenv)
	if err != nil {
		log.Error("config", "err", err)
		os.Exit(2)
	}
	if d, err := time.ParseDuration(os.Getenv("clouddl_NOSEED_AFTER")); err == nil && d > 0 {
		clouddl.NoSeedAfter = d
	}
	if cfg.Token == "" {
		log.Warn("SERVER_TOKEN unset: API is open; keep the server on the LAN only")
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	usage.Open(cfg.Data, map[string]usage.Limit{
		"TMDB": {Note: "No daily cap. TMDB refuses bursts (429); the server then waits out Retry-After and serves its cache."},
	}, log)
	lib := mediaserver.New(cfg, log)
	tmdb := meta.NewTMDB(cfg.TMDBToken, cfg.Data, log)
	// Start-up probes run beside the server so a slow or dead upstream never
	// delays listening; /server.json reports each feature as it answers.
	if lib != nil {
		go lib.Probe(ctx)
	}
	if tmdb != nil {
		go tmdb.Probe(ctx)
	}

	pluginList, err := plugins.Parse(cfg.Plugins)
	if err != nil {
		log.Error("MARQUEE_PLUGINS", "err", err) // the good entries still load
	}
	// HTTP plugins added by address on the admin page (Settings, Plugins, Browse)
	added := map[string]*url.URL{}
	var addedRaw map[string]string
	if json.Unmarshal([]byte(st.Getenv("PLUGIN_HTTP")), &addedRaw) == nil {
		for id, raw := range addedRaw {
			if u, err := url.Parse(raw); err == nil && u.Host != "" {
				added[id] = u
			}
		}
	}
	ext := plugins.New(ctx, plugins.Options{List: pluginList, Token: cfg.PluginToken, FetchToken: cfg.PluginFetchToken, Data: cfg.Data, Log: log,
		Added: added,
		SaveAdded: func(m map[string]string) error {
			b, _ := json.Marshal(m)
			return st.Set(map[string]string{"PLUGIN_HTTP": string(b)})
		}})
	go ext.Watch(ctx)

	var scrubber httpapi.Scrubber
	if cfg.ScrubEnabled {
		s, err := scrub.New(cfg, log)
		if err != nil {
			log.Error("scrub disabled", "err", err)
		} else {
			scrubber = s
		}
	}

	db, err := prefs.Open(cfg.Data)
	if err != nil {
		log.Error("prefs: open database; /prefs answers 503", "err", err)
		db = nil
	} else {
		defer db.Close()
	}

	srv := &http.Server{
		Addr: cfg.Listen,
		Handler: httpapi.New(httpapi.Options{
			Config: cfg,
			Log:    log,

			Library:  lib,
			TMDB:     tmdb,
			movielib:   movielib.New(cfg.movielibURL, cfg.movielibKey, log),
			sportlib: sportlib.New(cfg.sportlibURL, cfg.sportlibKey, log),
			showlib:   showlib.New(cfg.showlibURL, cfg.showlibKey, log),
			clouddl:   clouddl.New(cfg.clouddlURL, cfg.clouddlKey, log),
			Scrub:    scrubber,

			Settings: st,
			TVs:      tvs.Open(cfg.Data),
			Grabs:    httpapi.OpenGrabs(cfg.Data),
			Plugins:  ext,
			Shared:   shared.Open(cfg.Data),
			Prefs:    db,
		}),
		ReadHeaderTimeout: 10 * time.Second,
	}

	errc := make(chan error, 1)
	go func() {
		log.Info("listening", "addr", cfg.Listen, "version", config.Version)
		errc <- srv.ListenAndServe()
	}()

	select {
	case err := <-errc:
		if !errors.Is(err, http.ErrServerClosed) {
			log.Error("server", "err", err)
			os.Exit(1)
		}
	case <-ctx.Done():
		sctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = srv.Shutdown(sctx)
	}
}
