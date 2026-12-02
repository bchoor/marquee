package httpapi

import (
	"net/http"
	"time"

	"github.com/bchoor/marquee-server/internal/usage"
)

// events is a server-sent event stream, so a TV hears about changes instead
// of polling. Each event is a name with an empty JSON body; the TV reloads
// what it names:
//
//	event: trakt.rows     the curated Trakt rows changed (GET /trakt/rows)
//	event: trakt.progress the watch state changed (GET /trakt/progress)
//	event: movielib.queue   the download queue changed (GET /movielib/queue)
//
// A comment line every 25 s keeps proxies from closing an idle stream.
func (s *server) events(w http.ResponseWriter, r *http.Request) {
	fl, ok := w.(http.Flusher)
	if !ok {
		http.Error(w, "streaming unsupported", http.StatusInternalServerError)
		return
	}
	h := w.Header()
	h.Set("Content-Type", "text/event-stream")
	h.Set("Cache-Control", "no-store")
	h.Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write([]byte(": hello\n\n"))
	fl.Flush()

	defer s.TVs.Live(usage.ClientOf(r.Context()))()

	var trakt, prog <-chan struct{}
	if s.Trakt != nil {
		ch, stop := s.Trakt.Subscribe()
		defer stop()
		trakt = ch
		pch, pstop := s.Trakt.SubscribeProgress()
		defer pstop()
		prog = pch
	}
	dl, stopDL := downloads.subscribe(s)
	defer stopDL()
	beat := time.NewTicker(25 * time.Second)
	defer beat.Stop()
	for {
		var msg string
		select {
		case <-r.Context().Done():
			return
		case <-beat.C:
			msg = ": ping\n\n"
		case <-trakt:
			msg = "event: trakt.rows\ndata: {}\n\n"
		case <-prog:
			msg = "event: trakt.progress\ndata: {}\n\n"
		case <-dl:
			msg = "event: movielib.queue\ndata: {}\n\n"
		}
		if _, err := w.Write([]byte(msg)); err != nil {
			return
		}
		fl.Flush()
	}
}
