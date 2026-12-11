package extensions

// The host keeps two things for every extension, so an extension holds no
// cache or watch history of its own (docs/extensions.md, "Cache and history"):
//
//   - Answers. A catalog answer that carries Cache-Control: max-age=N is kept
//     per profile in <data>/extensions/<id>/cache/ and survives restarts. The
//     next call gets the kept copy at once; when it is older than N seconds the
//     host asks the extension again in the background, at most once at a time.
//     Nothing is fetched on a timer: an answer nobody asks for is never renewed.
//     A POST, PUT or DELETE through the host (progress, sign-in, settings)
//     marks the profile's answers old, so the next look renews them.
//   - History. Each POST stream/progress is kept per profile in
//     <data>/extensions/<id>/history.json before it goes on to the extension.
//     A wasm extension reads it with mq_history.

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	cacheBodyMax   = 8 << 20 // a larger answer is passed on but not kept
	cacheMaxAgeMax = 7 * 24 * 3600
	historyMax     = 2000 // entries per profile; the oldest go first
)

type cacheEntry struct {
	At      time.Time       `json:"at"`
	MaxAgeS int             `json:"max_age_s"`
	Profile string          `json:"profile"`
	Path    string          `json:"path"`
	Version string          `json:"version"`
	Stale   bool            `json:"stale,omitempty"`
	Body    json.RawMessage `json:"body"`
}

func (e *cacheEntry) old() bool {
	return e.Stale || time.Since(e.At) > time.Duration(e.MaxAgeS)*time.Second
}

// answerCache is one extension's kept answers.
type answerCache struct {
	dir string // <data>/extensions/<id>/cache; "" keeps answers in memory only
	log *slog.Logger

	mu      sync.Mutex
	entries map[string]*cacheEntry
	loaded  map[string]bool // keys looked for on disk
	busy    map[string]bool // keys being renewed
}

func (rt *runtime) cacheFor(dir string) *answerCache {
	rt.kvMu.Lock()
	defer rt.kvMu.Unlock()
	if c := rt.caches[dir]; c != nil {
		return c
	}
	c := &answerCache{log: rt.log, entries: map[string]*cacheEntry{}, loaded: map[string]bool{}, busy: map[string]bool{}}
	if dir != "" {
		c.dir = filepath.Join(dir, "cache")
	}
	if rt.caches == nil {
		rt.caches = map[string]*answerCache{}
	}
	rt.caches[dir] = c
	return c
}

func cacheKey(version, profile, path string) string {
	s := sha256.Sum256([]byte(version + "\n" + profile + "\n" + path))
	return hex.EncodeToString(s[:16])
}

func (c *answerCache) get(key string) *cacheEntry {
	c.mu.Lock()
	defer c.mu.Unlock()
	if e := c.entries[key]; e != nil || c.loaded[key] || c.dir == "" {
		return e
	}
	c.loaded[key] = true
	b, err := os.ReadFile(filepath.Join(c.dir, key+".json"))
	if err != nil {
		return nil
	}
	var e cacheEntry
	if json.Unmarshal(b, &e) != nil || len(e.Body) == 0 {
		return nil
	}
	c.entries[key] = &e
	return &e
}

func (c *answerCache) put(key string, e *cacheEntry) {
	c.mu.Lock()
	c.entries[key] = e
	c.loaded[key] = true
	c.mu.Unlock()
	c.write(key, e)
}

func (c *answerCache) write(key string, e *cacheEntry) {
	if c.dir == "" {
		return
	}
	b, err := json.Marshal(e)
	if err == nil {
		err = writeFileAtomic(filepath.Join(c.dir, key+".json"), b, 0o600)
	}
	if err != nil {
		c.log.Warn("extension cache not saved", "err", err)
	}
}

// markOld makes every kept answer of a profile ("" for all of them) old, so
// the next look renews it. Answers still on disk are read in first.
func (c *answerCache) markOld(profile string) {
	c.loadAll()
	c.mu.Lock()
	var changed []string
	for k, e := range c.entries {
		if (profile == "" || e.Profile == profile) && !e.Stale {
			e.Stale = true
			changed = append(changed, k)
		}
	}
	snap := map[string]cacheEntry{}
	for _, k := range changed {
		snap[k] = *c.entries[k]
	}
	c.mu.Unlock()
	for k, e := range snap {
		c.write(k, &e)
	}
}

// loadAll reads in every answer still only on disk.
func (c *answerCache) loadAll() {
	if c.dir == "" {
		return
	}
	names, err := os.ReadDir(c.dir)
	if err != nil {
		return
	}
	for _, n := range names {
		if k, ok := strings.CutSuffix(n.Name(), ".json"); ok {
			c.get(k)
		}
	}
}

// claim marks a key as being renewed; false when it already is.
func (c *answerCache) claim(key string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.busy[key] {
		return false
	}
	c.busy[key] = true
	return true
}

func (c *answerCache) done(key string) {
	c.mu.Lock()
	delete(c.busy, key)
	c.mu.Unlock()
}

// maxAge reads Cache-Control: max-age=N; 0 means do not keep.
func maxAge(h http.Header) int {
	for _, part := range strings.Split(h.Get("Cache-Control"), ",") {
		part = strings.TrimSpace(strings.ToLower(part))
		if part == "no-store" || part == "no-cache" {
			return 0
		}
		if v, ok := strings.CutPrefix(part, "max-age="); ok {
			n, err := strconv.Atoi(v)
			if err != nil || n <= 0 {
				return 0
			}
			return min(n, cacheMaxAgeMax)
		}
	}
	return 0
}

// cacheOf is the extension's answer cache.
func (h *Host) cacheOf(p *extension) *answerCache {
	dir := ""
	if h.dir != "" {
		dir = h.extensionDir(p.id)
	}
	return h.rt.cacheFor(dir)
}

// ask is one GET to an extension: the body and how long it may be kept.
func (h *Host) ask(ctx context.Context, p *extension, hdr http.Header, path string) ([]byte, int, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, p.base.String()+path, nil)
	if err != nil {
		return nil, 0, err
	}
	h.sign(req, p.id)
	for _, k := range []string{"X-Marquee-Profile", "X-Marquee-Client"} {
		if v := hdr.Get(k); v != "" {
			req.Header.Set(k, v)
		}
	}
	client := h.clientFor(p, 60*time.Second) // a long season list takes a while
	resp, err := client.Do(req)
	if err != nil {
		return nil, 0, errors.New("extension unreachable")
	}
	defer resp.Body.Close()
	switch {
	case resp.StatusCode == http.StatusNotFound:
		return nil, 0, errMiss
	case resp.StatusCode != http.StatusOK:
		return nil, 0, fmt.Errorf("extension answered %d", resp.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, 32<<20+1))
	if err != nil {
		return nil, 0, errors.New("extension answer cut off")
	}
	if len(b) > 32<<20 {
		return nil, 0, errors.New("extension answer over 32 MB")
	}
	return b, maxAge(resp.Header), nil
}

// cached answers a GET from the kept copy when there is one, renewing it in
// the background when old, and asks the extension otherwise.
func (h *Host) cached(ctx context.Context, p *extension, r *http.Request, path string) ([]byte, error) {
	prof := r.Header.Get("X-Marquee-Profile")
	p.mu.Lock()
	ver := ""
	if p.st.Manifest != nil {
		ver = p.st.Manifest.Version
	}
	p.mu.Unlock()
	c := h.cacheOf(p)
	key := cacheKey(ver, prof, path)
	if e := c.get(key); e != nil {
		if e.old() && c.claim(key) {
			hdr := r.Header.Clone()
			go func() {
				defer c.done(key)
				ctx, cancel := context.WithTimeout(h.ctx, 2*time.Minute)
				defer cancel()
				h.renew(ctx, p, c, key, prof, ver, hdr, path)
			}()
		}
		return e.Body, nil
	}
	b, age, err := h.ask(ctx, p, r.Header, path)
	if err != nil {
		return nil, err
	}
	if age > 0 && len(b) <= cacheBodyMax && json.Valid(b) {
		c.put(key, &cacheEntry{At: time.Now(), MaxAgeS: age, Profile: prof, Path: path, Version: ver, Body: b})
	}
	return b, nil
}

func (h *Host) renew(ctx context.Context, p *extension, c *answerCache, key, prof, ver string, hdr http.Header, path string) {
	b, age, err := h.ask(ctx, p, hdr, path)
	if err != nil {
		// the old copy stays; it is tried again on the next look
		h.log.Warn("extension cache renew failed", "id", p.id, "host", p.base.Host, "err", err)
		return
	}
	if age > 0 && len(b) <= cacheBodyMax && json.Valid(b) {
		c.put(key, &cacheEntry{At: time.Now(), MaxAgeS: age, Profile: prof, Path: path, Version: ver, Body: b})
	}
}

/* ---------- history ---------- */

// HistoryEntry is where a profile left one title of an extension.
type HistoryEntry struct {
	Series     string    `json:"series"`
	Season     int       `json:"season"`
	Episode    int       `json:"episode"`
	Ms         int64     `json:"ms"`
	DurationMs int64     `json:"duration_ms"`
	Finished   bool      `json:"finished"`
	At         time.Time `json:"at"`
}

// historyStore is one extension's history: profile -> series -> last spot.
type historyStore struct {
	path string
	log  *slog.Logger

	mu sync.Mutex
	m  map[string]map[string]HistoryEntry
}

func (rt *runtime) historyFor(dir string) *historyStore {
	rt.kvMu.Lock()
	defer rt.kvMu.Unlock()
	if s := rt.hist[dir]; s != nil {
		return s
	}
	s := &historyStore{log: rt.log, m: map[string]map[string]HistoryEntry{}}
	if dir != "" {
		s.path = filepath.Join(dir, "history.json")
		if b, err := os.ReadFile(s.path); err == nil {
			if json.Unmarshal(b, &s.m) != nil {
				moveAside(s.path, rt.log)
				s.m = map[string]map[string]HistoryEntry{}
			}
		}
	}
	if rt.hist == nil {
		rt.hist = map[string]*historyStore{}
	}
	rt.hist[dir] = s
	return s
}

func (h *Host) historyOf(id string) *historyStore {
	dir := ""
	if h.dir != "" {
		dir = h.extensionDir(id)
	}
	return h.rt.historyFor(dir)
}

// add keeps one progress report. 90% or more counts as finished.
func (s *historyStore) add(profile string, e HistoryEntry) {
	if e.Series == "" || e.DurationMs <= 0 || len(e.Series) > 256 || len(profile) > 128 {
		return
	}
	e.Finished = e.Ms*10 >= e.DurationMs*9
	e.At = time.Now().UTC()
	s.mu.Lock()
	p := s.m[profile]
	if p == nil {
		p = map[string]HistoryEntry{}
		s.m[profile] = p
	}
	p[e.Series] = e
	if len(p) > historyMax {
		var oldK string
		var oldT time.Time
		for k, v := range p {
			if oldK == "" || v.At.Before(oldT) {
				oldK, oldT = k, v.At
			}
		}
		delete(p, oldK)
	}
	b, err := json.Marshal(s.m)
	s.mu.Unlock()
	if s.path == "" {
		return
	}
	if err == nil {
		err = writeFileAtomic(s.path, b, 0o600)
	}
	if err != nil {
		s.log.Warn("extension history not saved", "err", err)
	}
}

// list is a profile's history, newest first.
func (s *historyStore) list(profile string) []HistoryEntry {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]HistoryEntry, 0, len(s.m[profile]))
	for _, e := range s.m[profile] {
		out = append(out, e)
	}
	for i := 1; i < len(out); i++ { // insertion sort: lists are small
		for j := i; j > 0 && out[j].At.After(out[j-1].At); j-- {
			out[j], out[j-1] = out[j-1], out[j]
		}
	}
	return out
}
