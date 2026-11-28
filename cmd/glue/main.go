// Command glue is the marquee-glue HTTP server.
package main

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/bchoor/marquee-glue/internal/config"
	"github.com/bchoor/marquee-glue/internal/httpapi"
	"github.com/bchoor/marquee-glue/internal/scrub"
)

func main() {
	log := slog.New(slog.NewTextHandler(os.Stderr, nil))

	cfg, err := config.Load(os.Getenv)
	if err != nil {
		log.Error("config", "err", err)
		os.Exit(2)
	}
	if cfg.Token == "" {
		log.Warn("GLUE_TOKEN unset: API is open; keep glue on the LAN only")
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	probe := config.RunProbes(ctx, cfg, log)

	var scrubber httpapi.Scrubber
	if cfg.ScrubEnabled && probe.FFmpeg != "" {
		s, err := scrub.New(ctx, cfg, probe, log)
		if err != nil {
			log.Error("scrub disabled", "err", err)
		} else {
			scrubber = s
		}
	}

	srv := &http.Server{
		Addr: cfg.Listen,
		Handler: httpapi.New(httpapi.Options{
			Config: cfg,
			Probe:  probe,
			Log:    log,
			Scrub:  scrubber,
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
