package httpapi

import (
	"context"
	"encoding/json"
	"net/http"
	"time"

	"github.com/bchoor/marquee/server/internal/plugins"
	"github.com/bchoor/marquee/server/internal/usage"
)

// downloadQueue is GET /downloads: the queue of every download plugin that is
// up, merged, each entry with its "plugin". ?keys= goes to each plugin as is.
// A plugin that errors is skipped and named in "errors".
func (s *server) downloadQueue(w http.ResponseWriter, r *http.Request) {
	q, errs := s.Plugins.DownloadQueue(r.Context(), r.URL.Query().Get("keys"))
	out := map[string]any{"queue": q}
	if len(errs) > 0 {
		out["errors"] = errs
	}
	writeJSON(w, http.StatusOK, "no-store", out)
}

// downloadPlugins is GET /downloads/plugins: [{id,name,kinds,send}].
func (s *server) downloadPlugins(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, "no-store", s.Plugins.DownloadPlugins())
}

func downloadMsg(e plugins.DownloadEvent) string {
	b, _ := json.Marshal(map[string]string{"type": "download", "plugin": e.Plugin, "item": e.Item, "state": e.State})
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

// subscribeMsgs listens for plugin download events. The first listener starts
// the 30 s poll of the plugins' queues and wires the plugins' webhook events.
func (h *hub) subscribeMsgs(s *server) (<-chan string, func()) {
	ch := make(chan string, 16)
	h.mu.Lock()
	h.msgs[ch] = true
	start := !h.pstart
	h.pstart = true
	h.mu.Unlock()
	if start && s.Plugins != nil {
		s.Plugins.OnDownload(func(e plugins.DownloadEvent) { h.publish(downloadMsg(e)) })
		go h.watchPlugins(s)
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

// watchPlugins reads the merged queue every 30 s while anyone listens and
// sends an event for each entry whose state changed since the last read.
func (h *hub) watchPlugins(s *server) {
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
		q, errs := s.Plugins.DownloadQueue(ctx, "")
		cancel()
		seen := map[string]string{}
		for _, e := range q {
			plugin, _ := e["plugin"].(string)
			key, _ := e["key"].(string)
			item, _ := e["item"].(string)
			state, _ := e["state"].(string)
			if item == "" {
				item = key
			}
			id := plugin + "|" + key
			seen[id] = state
			if !first && last[id] != state {
				h.publish(downloadMsg(plugins.DownloadEvent{Plugin: plugin, Item: item, State: state}))
			}
		}
		for id, st := range last { // a plugin that errored keeps its last known states
			if _, ok := seen[id]; !ok && errs[pluginOf(id)] != "" {
				seen[id] = st
			}
		}
		last, first = seen, false
	}
}

func pluginOf(id string) string {
	for i := 0; i < len(id); i++ {
		if id[i] == '|' {
			return id[:i]
		}
	}
	return id
}
