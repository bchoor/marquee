// Package extensions is the extension host: it passes the app's requests through
// to extensions that answer the contract in docs/extensions.md.
//
// An extension is either a WebAssembly module run inside this process (wasm.go,
// installed through registry.go from a URL, an upload or a file path), or a
// separate HTTP service known by its base URL. Both are reached the same way:
// a wasm extension has a RoundTripper that calls the module instead of the
// network. No provider code is built into this binary.
package extensions

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

// API is the contract version this host speaks; an extension whose manifest
// declares another major version is listed but not served.
const API = 1

// Ops are the operations an extension may answer. Anything else under
// /extensions/{id}/ is refused by the host before it reaches the extension.
var Ops = []string{"manifest", "signin", "catalog", "stream", "license", "settings", "download"}

var idRE = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{0,31}$`)

// Manifest is what an extension says about itself at GET /manifest.
type Manifest struct {
	ID           string   `json:"id"`
	Name         string   `json:"name"`
	Version      string   `json:"version"`
	API          int      `json:"api"`
	Capabilities []string `json:"capabilities"`
	SignIn       []string `json:"signin,omitempty"` // device_code, password
	Live         bool     `json:"live,omitempty"`
	SettingsPage bool     `json:"settings_page,omitempty"`
	// ProfileMap: the extension answers GET/PUT /settings/profile-map?profile=<key> (docs/extensions.md),
	// so the admin page can map each TV profile to one of the extension account's own profiles.
	ProfileMap bool          `json:"profile_map,omitempty"`
	Download   *DownloadInfo `json:"download,omitempty"`
	// Views are what the admin page shows of the extension per profile (views.go).
	Views []ViewDecl `json:"views,omitempty"`
}

// Status is one extension as GET /extensions lists it.
type Status struct {
	ID       string    `json:"id"`
	Kind     string    `json:"kind"` // wasm or http
	Up       bool      `json:"up"`
	Disabled bool      `json:"disabled,omitempty"`
	SHA256   string    `json:"sha256,omitempty"`
	Error    string    `json:"error,omitempty"`
	Manifest *Manifest `json:"manifest,omitempty"`
	Checked  time.Time `json:"checked"`
	// Origin of an HTTP extension: "env" (MARQUEE_EXTENSIONS) or "added" (by address
	// on the admin page). Host is its address's host, never the full URL.
	Origin string `json:"origin,omitempty"`
	Host   string `json:"host,omitempty"`
}

const (
	kindHTTP = "http"
	kindWasm = "wasm"

	originEnv   = "env"
	originAdded = "added"
)

type extension struct {
	id     string
	kind   string
	origin string // HTTP extensions: originEnv or originAdded
	base   *url.URL
	proxy  *httputil.ReverseProxy
	rt     http.RoundTripper // nil: the network

	mu       sync.Mutex
	st       Status
	wasm     *wasmExtension
	disabled bool
	stopTick context.CancelFunc
}

func (p *extension) wasmExtension() *wasmExtension {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.disabled {
		return nil
	}
	return p.wasm
}

// setWasm puts a module (nil to unload) and its on/off state in place in one
// step, and runs its tick only while it is on. The old module is freed once
// calls already running on it are done with their instance.
func (p *extension) setWasm(ctx context.Context, w *wasmExtension, enabled bool) {
	p.mu.Lock()
	old := p.wasm
	if p.stopTick != nil {
		p.stopTick()
		p.stopTick = nil
	}
	p.wasm, p.disabled = w, !enabled
	if w != nil && enabled {
		tctx, cancel := context.WithCancel(ctx)
		p.stopTick = cancel
		go w.tick(tctx)
	}
	p.mu.Unlock()
	if old != nil && old != w {
		go func() { time.Sleep(time.Duration(maxCallS) * time.Second); old.close() }()
	}
}

// setEnabled turns the loaded module on or off; the caller holds installMu.
func (p *extension) setEnabled(ctx context.Context, on bool) {
	p.mu.Lock()
	w := p.wasm
	p.mu.Unlock()
	p.setWasm(ctx, w, on)
}

// Host holds the configured extensions.
type Host struct {
	log        *slog.Logger
	token      string // sent to every HTTP extension as X-Marquee-Extension-Token
	client     *http.Client
	ctx        context.Context
	dir        string // <data>/extensions; "" when there is no data dir
	fetchToken string // bearer token for extension downloads from GitHub
	rt         *runtime
	reg        *registry
	installMu  sync.Mutex
	secMu      sync.Mutex

	mu         sync.Mutex
	extensions map[string]*extension
	onDownload func(DownloadEvent)

	added     map[string]string             // HTTP extensions added on the admin page: id -> base URL; guarded by mu
	saveAdded func(map[string]string) error // persists added
}

// Options configure New.
type Options struct {
	List       map[string]*url.URL // MARQUEE_EXTENSIONS, parsed
	Token      string
	FetchToken string // MARQUEE_EXTENSION_FETCH_TOKEN
	Data       string // the server's data dir; extensions live in <data>/extensions
	Log        *slog.Logger

	// Added are the HTTP extensions put in by address on the admin page (id ->
	// base URL), and SaveAdded stores the list again when it changes.
	Added     map[string]*url.URL
	SaveAdded func(map[string]string) error
}

// Parse reads "id=url,id=url". A URL is an HTTP extension's base URL, or a wasm
// extension to install: a file:// path or an http(s) URL ending in .wasm.
// An empty string means none.
func Parse(s string) (map[string]*url.URL, error) {
	out := map[string]*url.URL{}
	var errs []string
	for _, part := range strings.Split(s, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		id, raw, ok := strings.Cut(part, "=")
		id = strings.TrimSpace(id)
		u, err := url.Parse(strings.TrimRight(strings.TrimSpace(raw), "/"))
		switch {
		case !ok || !idRE.MatchString(id):
			errs = append(errs, fmt.Sprintf("%q: id must be lower-case letters, digits and dashes", id))
		case err == nil && u.Scheme == "file" && strings.HasSuffix(u.Path, ".wasm"):
			if out[id] != nil {
				errs = append(errs, fmt.Sprintf("%s: listed twice", id))
			} else {
				out[id] = u
			}
		case err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "":
			errs = append(errs, fmt.Sprintf("%s: not an http(s) URL or a file:// path to a .wasm", id))
		case out[id] != nil:
			errs = append(errs, fmt.Sprintf("%s: listed twice", id))
		default:
			out[id] = u
		}
	}
	if len(errs) > 0 {
		return out, errors.New(strings.Join(errs, "; "))
	}
	return out, nil
}

func isWasm(u *url.URL) bool { return u.Scheme == "file" || strings.HasSuffix(u.Path, ".wasm") }

// New returns the host: HTTP extensions from the list, and every wasm extension
// installed in <data>/extensions plus the wasm entries of the list. With none of
// either, every extension route answers 404 and /extensions an empty list.
func New(ctx context.Context, o Options) *Host {
	h := &Host{log: o.Log, token: o.Token, fetchToken: o.FetchToken, ctx: ctx,
		client: &http.Client{Timeout: 10 * time.Second}, extensions: map[string]*extension{},
		added: map[string]string{}, saveAdded: o.SaveAdded}
	if o.Data != "" {
		h.dir = filepath.Join(o.Data, "extensions")
		migrateLegacyDir(o.Data, h.dir, o.Log)
	}
	h.rt = newRuntime(h.dir, o.Log)
	h.reg = openRegistry(h.dir, o.Log)
	wasmCfg := map[string]string{}
	for id, base := range o.List {
		if isWasm(base) {
			if h.dir == "" {
				o.Log.Error("MARQUEE_EXTENSIONS", "id", id, "err", "wasm extensions need DATA_DIR")
				continue
			}
			wasmCfg[id] = base.String()
			continue
		}
		p := &extension{id: id, kind: kindHTTP, origin: originEnv, base: base, st: Status{ID: id, Kind: kindHTTP, Origin: originEnv, Host: base.Host}}
		p.proxy = h.newProxy(p)
		h.extensions[id] = p
	}
	for id, base := range o.Added {
		if h.extensions[id] != nil {
			o.Log.Warn("extension added on the admin page shares an id with one in MARQUEE_EXTENSIONS: the environment wins", "id", id)
			continue
		}
		p := &extension{id: id, kind: kindHTTP, origin: originAdded, base: base, st: Status{ID: id, Kind: kindHTTP, Origin: originAdded, Host: base.Host}}
		p.proxy = h.newProxy(p)
		h.extensions[id] = p
		h.added[id] = base.String()
	}
	if h.dir != "" {
		// compiling takes a moment per extension the first time: the server
		// listens meanwhile, and each extension answers once it is loaded
		go h.loadInstalled(ctx, wasmCfg)
	}
	return h
}

func (h *Host) get(id string) *extension {
	if h == nil {
		return nil
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.extensions[id]
}

func (h *Host) all() []*extension {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := make([]*extension, 0, len(h.extensions))
	for _, p := range h.extensions {
		out = append(out, p)
	}
	return out
}

// swap puts a freshly compiled wasm extension in place, creating its entry the
// first time; the caller holds installMu.
func (h *Host) swap(id string, w *wasmExtension, enabled bool) {
	h.mu.Lock()
	p := h.extensions[id]
	if p == nil {
		p = &extension{id: id, kind: kindWasm, base: &url.URL{Scheme: "http", Host: id + ".wasm"}, st: Status{ID: id, Kind: kindWasm}}
		p.rt = transport{w: p.wasmExtension}
		p.proxy = h.newProxy(p)
		h.extensions[id] = p
	}
	h.mu.Unlock()
	p.setWasm(h.ctx, w, enabled)
	h.check(h.ctx, p)
}

// clientFor is the HTTP client that reaches an extension.
func (h *Host) clientFor(p *extension, timeout time.Duration) *http.Client {
	return &http.Client{Timeout: timeout, Transport: p.rt}
}

// Watch reads every manifest now and every five minutes.
func (h *Host) Watch(ctx context.Context) {
	if h == nil {
		return
	}
	t := time.NewTicker(5 * time.Minute)
	defer t.Stop()
	for {
		for _, p := range h.all() {
			if p.kind == kindHTTP {
				h.check(ctx, p)
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

func (h *Host) check(ctx context.Context, p *extension) {
	st := Status{ID: p.id, Kind: p.kind, Checked: time.Now().UTC()}
	if p.kind == kindHTTP {
		st.Origin, st.Host = p.origin, p.base.Host
	}
	if w := p.wasmExtension(); w != nil {
		st.SHA256 = w.sha
	}
	p.mu.Lock()
	st.Disabled = p.disabled
	p.mu.Unlock()
	if st.Disabled {
		p.mu.Lock()
		p.st = st
		p.mu.Unlock()
		return
	}
	m, err := h.manifest(ctx, p)
	switch {
	case err != nil:
		st.Error = err.Error()
	case m.API != API:
		st.Error = fmt.Sprintf("extension speaks api %d, host speaks %d", m.API, API)
		st.Manifest = m
	default:
		st.Up, st.Manifest = true, m
	}
	p.mu.Lock()
	was := p.st.Up
	p.st = st
	p.mu.Unlock()
	if st.Up != was || !st.Up {
		h.log.Info("extension", "id", p.id, "host", p.base.Host, "up", st.Up, "err", st.Error)
	}
}

func (h *Host) manifest(ctx context.Context, p *extension) (*Manifest, error) {
	m, err := h.manifestFrom(ctx, h.clientFor(p, 10*time.Second), p.base, p.id)
	if err != nil {
		return nil, err
	}
	if m.ID != p.id {
		return nil, fmt.Errorf("manifest id %q does not match configured id", m.ID)
	}
	return m, nil
}

// manifestFrom reads GET /manifest at base. The error text never holds the URL.
func (h *Host) manifestFrom(ctx context.Context, c *http.Client, base *url.URL, id string) (*Manifest, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, base.String()+"/manifest", nil)
	if err != nil {
		return nil, err
	}
	h.sign(req, id)
	resp, err := c.Do(req)
	if err != nil {
		return nil, errors.New("unreachable") // the error text holds the URL; keep it out
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("manifest answered %d", resp.StatusCode)
	}
	var m Manifest
	if err := json.NewDecoder(http.MaxBytesReader(nil, resp.Body, 1<<20)).Decode(&m); err != nil {
		return nil, errors.New("manifest is not valid JSON")
	}
	return &m, nil
}

// sign adds the extension token: the extension's own MARQUEE_EXTENSION_TOKEN_<ID> when set,
// else the shared MARQUEE_EXTENSION_TOKEN. An own token keeps one extension from calling
// another with what it was sent. id is empty while an address is added, before its id is known.
func (h *Host) sign(r *http.Request, id string) {
	t := h.token
	if id != "" {
		if own := strings.TrimSpace(os.Getenv("MARQUEE_EXTENSION_TOKEN_" + envPart(id))); own != "" {
			t = own
		}
	}
	if t != "" {
		r.Header.Set("X-Marquee-Extension-Token", t)
		r.Header.Set("X-Marquee-Plugin-Token", t) // extensions built before the rename read this one
	}
}

// List is every configured extension, sorted by id.
func (h *Host) List() []Status {
	if h == nil {
		return []Status{}
	}
	ps := h.all()
	out := make([]Status, 0, len(ps))
	for _, p := range ps {
		p.mu.Lock()
		out = append(out, p.st)
		p.mu.Unlock()
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

// Serve passes /extensions/{id}/{op}/{rest...} to the extension as /{op}/{rest...}.
func (h *Host) Serve(w http.ResponseWriter, r *http.Request, id, op, rest string) {
	p := h.get(id)
	if p == nil || p.isDisabled() {
		jsonError(w, http.StatusNotFound, "no extension "+safe(id))
		return
	}
	if !knownOp(op) {
		jsonError(w, http.StatusNotFound, "unknown operation "+safe(op))
		return
	}
	p.mu.Lock()
	up, why := p.st.Up, p.st.Error
	p.mu.Unlock()
	if !up && op != "manifest" {
		// one fresh look before refusing, so an extension started after the host works at once
		h.check(r.Context(), p)
		p.mu.Lock()
		up, why = p.st.Up, p.st.Error
		p.mu.Unlock()
		if !up {
			jsonError(w, http.StatusBadGateway, "extension "+id+" is down: "+why)
			return
		}
	}
	for _, seg := range strings.Split(rest, "/") {
		if seg == ".." || seg == "." || strings.Contains(seg, "\\") {
			jsonError(w, http.StatusBadRequest, "bad extension path")
			return
		}
	}
	r2 := r.Clone(r.Context())
	r2.URL.Path = "/" + op
	if rest != "" {
		r2.URL.Path += "/" + rest
	}
	r2.URL.RawPath = ""
	r2.Header.Del("Authorization") // the server token is ours, never the extension's
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		h.noteChange(r2, p, op, rest)
	}
	start := time.Now()
	rw := &status{ResponseWriter: w, code: http.StatusOK}
	if op == "download" && rest == "hook" && r.Method == http.MethodPost {
		h.serveHook(rw, r2, p)
	} else {
		p.proxy.ServeHTTP(rw, r2)
	}
	// host, operation and status only: extension paths and queries can carry tokens and stream URLs
	h.log.Debug("extension call", "id", id, "op", op, "host", p.base.Host, "status", rw.code, "ms", time.Since(start).Milliseconds())
}

func (p *extension) isDisabled() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.disabled
}

func (h *Host) newProxy(p *extension) *httputil.ReverseProxy {
	return &httputil.ReverseProxy{
		Transport: p.rt,
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.SetURL(p.base)
			pr.Out.Host = p.base.Host
			h.sign(pr.Out, p.id)
		},
		// an extension answers on this server's own origin, next to /admin: its
		// pages run sandboxed (an opaque origin) and it sets no cookies
		ModifyResponse: func(resp *http.Response) error {
			resp.Header.Del("Set-Cookie")
			resp.Header.Set("X-Content-Type-Options", "nosniff")
			resp.Header.Set("Content-Security-Policy", "sandbox allow-scripts allow-forms")
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, _ *http.Request, _ error) {
			h.log.Warn("extension unreachable", "id", p.id, "host", p.base.Host)
			p.mu.Lock()
			p.st.Up, p.st.Error = false, "unreachable"
			p.mu.Unlock()
			jsonError(w, http.StatusBadGateway, "extension "+p.id+" is unreachable")
		},
	}
}

func knownOp(op string) bool {
	for _, o := range Ops {
		if o == op {
			return true
		}
	}
	return false
}

// safe keeps a caller-supplied name short and printable before it is echoed.
func safe(s string) string {
	if len(s) > 32 {
		s = s[:32]
	}
	return strings.Map(func(r rune) rune {
		if r < 0x20 || r > 0x7e {
			return '?'
		}
		return r
	}, s)
}

func jsonError(w http.ResponseWriter, code int, msg string) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": msg})
}

type status struct {
	http.ResponseWriter
	code int
}

func (s *status) WriteHeader(c int) { s.code = c; s.ResponseWriter.WriteHeader(c) }

// Flush keeps streamed answers (sign-in polls, long lists) flowing.
func (s *status) Flush() {
	if f, ok := s.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

// migrateLegacyDir moves what an earlier release kept under <data>/plugins (each
// extension's .wasm, its rollback copy, its secrets and store) to <data>/extensions.
// It runs once: when the new folder is already there, nothing moves.
func migrateLegacyDir(data, dir string, log *slog.Logger) {
	old := filepath.Join(data, "plugins")
	if _, err := os.Stat(dir); err == nil {
		return
	}
	if _, err := os.Stat(old); err != nil {
		return
	}
	if err := os.Rename(old, dir); err != nil {
		log.Error("moving the old extensions folder", "err", err)
		return
	}
	ents, _ := os.ReadDir(dir)
	for _, e := range ents {
		if !e.IsDir() {
			continue
		}
		for from, to := range map[string]string{"plugin.wasm": "extension.wasm", "plugin.prev.wasm": "extension.prev.wasm"} {
			if _, err := os.Stat(filepath.Join(dir, e.Name(), from)); err == nil {
				_ = os.Rename(filepath.Join(dir, e.Name(), from), filepath.Join(dir, e.Name(), to))
			}
		}
	}
	log.Info("moved the extensions folder from the old name")
}

// noteChange runs before a call that may change what an extension answers: a
// progress report is kept in the profile's history, and the profile's kept
// answers turn old so the next look renews them (cache.go).
func (h *Host) noteChange(r *http.Request, p *extension, op, rest string) {
	prof := r.Header.Get("X-Marquee-Profile")
	if op == "stream" && rest == "progress" && r.Body != nil {
		b, err := io.ReadAll(io.LimitReader(r.Body, 1<<12+1))
		_ = r.Body.Close()
		r.Body = io.NopCloser(bytes.NewReader(b))
		r.ContentLength = int64(len(b))
		var e HistoryEntry
		if err == nil && len(b) <= 1<<12 && json.Unmarshal(b, &e) == nil {
			h.historyOf(p.id).add(prof, e)
		}
	}
	h.cacheOf(p).markOld(prof)
}
