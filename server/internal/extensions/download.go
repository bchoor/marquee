package extensions

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"sort"
	"sync"
	"time"
)

// DownloadInfo is the manifest's "download" field (docs/extensions.md, "Download").
type DownloadInfo struct {
	Kinds []string `json:"kinds"`          // movie, episode, event
	Send  bool     `json:"send,omitempty"` // answers POST /download/send
}

// DownloadEvent is one state change an extension reports at POST /download/hook.
type DownloadEvent struct {
	Extension string `json:"extension"`
	Item      string `json:"item"`
	State     string `json:"state"`
}

// DownloadExtension is one entry of GET /downloads/extensions.
type DownloadExtension struct {
	ID    string   `json:"id"`
	Name  string   `json:"name"`
	Kinds []string `json:"kinds"`
	Send  bool     `json:"send"`
}

// OnDownload sets the function called for each event an extension's hook reports.
func (h *Host) OnDownload(f func(DownloadEvent)) {
	if h == nil {
		return
	}
	h.mu.Lock()
	h.onDownload = f
	h.mu.Unlock()
}

// downloaders are the extensions that are up and list "download".
func (h *Host) downloaders() []*extension {
	var out []*extension
	for _, p := range h.all() {
		p.mu.Lock()
		m := p.st.Manifest
		ok := p.st.Up && !p.disabled && m != nil && m.Download != nil && hasCap(m, "download")
		p.mu.Unlock()
		if ok {
			out = append(out, p)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].id < out[j].id })
	return out
}

func hasCap(m *Manifest, c string) bool {
	for _, x := range m.Capabilities {
		if x == c {
			return true
		}
	}
	return false
}

// DownloadExtensions lists the extensions that offer downloads.
func (h *Host) DownloadExtensions() []DownloadExtension {
	out := []DownloadExtension{}
	if h == nil {
		return out
	}
	for _, p := range h.downloaders() {
		p.mu.Lock()
		m := p.st.Manifest
		p.mu.Unlock()
		kinds := m.Download.Kinds
		if kinds == nil {
			kinds = []string{}
		}
		out = append(out, DownloadExtension{ID: p.id, Name: m.Name, Kinds: kinds, Send: m.Download.Send})
	}
	return out
}

// DownloadQueue merges every download extension's GET /download/queue (same keys
// query), adding "extension" to each entry. An extension that errors is skipped and
// named in the second result.
func (h *Host) DownloadQueue(ctx context.Context, keys string) ([]map[string]any, map[string]string) {
	queue := []map[string]any{}
	errs := map[string]string{}
	if h == nil {
		return queue, errs
	}
	ps := h.downloaders()
	type res struct {
		q   []map[string]any
		err string
	}
	out := make([]res, len(ps))
	var wg sync.WaitGroup
	for i, p := range ps {
		wg.Add(1)
		go func() {
			defer wg.Done()
			out[i].q, out[i].err = h.extensionQueue(ctx, p, keys)
		}()
	}
	wg.Wait()
	for i, p := range ps {
		if out[i].err != "" {
			errs[p.id] = out[i].err
			continue
		}
		queue = append(queue, out[i].q...)
	}
	return queue, errs
}

func (h *Host) extensionQueue(ctx context.Context, p *extension, keys string) ([]map[string]any, string) {
	u := p.base.String() + "/download/queue"
	if keys != "" {
		u += "?keys=" + url.QueryEscape(keys)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, "bad request"
	}
	h.sign(req, p.id)
	resp, err := h.clientFor(p, 15*time.Second).Do(req)
	if err != nil {
		return nil, "unreachable" // the error text holds the URL; keep it out
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, "queue answered " + http.StatusText(resp.StatusCode)
	}
	var body struct {
		Queue []map[string]any `json:"queue"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(nil, resp.Body, 4<<20)).Decode(&body); err != nil {
		return nil, "queue is not valid JSON"
	}
	for _, e := range body.Queue {
		e["extension"] = p.id
		e["plugin"] = p.id // the name TVs on an older release read; dropped after this release
	}
	return body.Queue, ""
}

// bufWriter holds an extension's answer so the host can read it before passing it on.
type bufWriter struct {
	h    http.Header
	code int
	buf  bytes.Buffer
}

func (b *bufWriter) Header() http.Header         { return b.h }
func (b *bufWriter) WriteHeader(c int)           { b.code = c }
func (b *bufWriter) Write(p []byte) (int, error) { return b.buf.Write(p) }

// serveHook passes POST /download/hook through, then sends each event in the
// extension's answer {"events":[{"item","state"}]} to the OnDownload function.
func (h *Host) serveHook(w http.ResponseWriter, r *http.Request, p *extension) {
	bw := &bufWriter{h: http.Header{}, code: http.StatusOK}
	p.proxy.ServeHTTP(bw, r)
	for k, v := range bw.h {
		w.Header()[k] = v
	}
	w.WriteHeader(bw.code)
	_, _ = w.Write(bw.buf.Bytes())
	if bw.code/100 != 2 {
		return
	}
	var body struct {
		Events []DownloadEvent `json:"events"`
	}
	if json.Unmarshal(bw.buf.Bytes(), &body) != nil {
		return
	}
	h.mu.Lock()
	f := h.onDownload
	h.mu.Unlock()
	if f == nil {
		return
	}
	for _, e := range body.Events {
		e.Extension = p.id
		f(e)
	}
}
