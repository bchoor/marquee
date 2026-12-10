package httpapi

import (
	"context"
	"encoding/json"
	"net/http"
	"time"

	"github.com/bchoor/marquee/server/internal/extensions"
	"github.com/bchoor/marquee/server/internal/usage"
)

// downloadQueue is GET /downloads: the queue of every download extension that is
// up, merged, each entry with its "extension". ?keys= goes to each extension as is.
// An extension that errors is skipped and named in "errors".
func (s *server) downloadQueue(w http.ResponseWriter, r *http.Request) {
	q, errs := s.Extensions.DownloadQueue(r.Context(), r.URL.Query().Get("keys"))
	out := map[string]any{"queue": q}
	if len(errs) > 0 {
		out["errors"] = errs
	}
	writeJSON(w, http.StatusOK, "no-store", out)
}

// downloadExtensions is GET /downloads/extensions: [{id,name,kinds,send}].
func (s *server) downloadExtensions(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, "no-store", s.Extensions.DownloadExtensions())
}

func downloadMsg(e extensions.DownloadEvent) string {
	b, _ := json.Marshal(map[string]string{"type": "download", "extension": e.Extension, "item": e.Item, "state": e.State})
	return "event: download\ndata: " + string(b) + "\n\n"
}

// publish sends a named event to every /events listener.
func (h *hub) publish(msg string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for ch := range h.msgs {
		select {
		case ch <- msg:
		default:
		}
	}
}

// subscribeMsgs listens for extension download events. The first listener starts
// the 30 s poll of the extensions' queues and wires the extensions' webhook events.
func (h *hub) subscribeMsgs(s *server) (<-chan string, func()) {
	ch := make(chan string, 16)
	h.mu.Lock()
	h.msgs[ch] = true
	start := !h.pstart
	h.pstart = true
	h.mu.Unlock()
	if start && s.Extensions != nil {
		s.Extensions.OnDownload(func(e extensions.DownloadEvent) { h.publish(downloadMsg(e)) })
		go h.watchExtensions(s)
	}
	return ch, func() {
		h.mu.Lock()
		delete(h.msgs, ch)
		h.mu.Unlock()
	}
}

func (h *hub) msgListeners() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return len(h.msgs)
}

// watchExtensions reads the merged queue every 30 s while anyone listens and
// sends an event for each entry whose state changed since the last read.
func (h *hub) watchExtensions(s *server) {
	t := time.NewTicker(30 * time.Second)
	defer t.Stop()
	last := map[string]string{}
	first := true
	for ; ; <-t.C {
		if h.msgListeners() == 0 {
			first = true // after a quiet spell, learn the states again before speaking
			continue
		}
		ctx, cancel := context.WithTimeout(usage.WithClient(context.Background(), "server"), 20*time.Second)
		q, errs := s.Extensions.DownloadQueue(ctx, "")
		cancel()
		seen := map[string]string{}
		for _, e := range q {
			extension, _ := e["extension"].(string)
			key, _ := e["key"].(string)
			item, _ := e["item"].(string)
			state, _ := e["state"].(string)
			if item == "" {
				item = key
			}
			id := extension + "|" + key
			seen[id] = state
			if !first && last[id] != state {
				h.publish(downloadMsg(extensions.DownloadEvent{Extension: extension, Item: item, State: state}))
			}
		}
		for id, st := range last { // an extension that errored keeps its last known states
			if _, ok := seen[id]; !ok && errs[extensionOf(id)] != "" {
				seen[id] = st
			}
		}
		last, first = seen, false
	}
}

func extensionOf(id string) string {
	for i := 0; i < len(id); i++ {
		if id[i] == '|' {
			return id[:i]
		}
	}
	return id
}
