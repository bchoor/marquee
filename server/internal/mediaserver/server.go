// Package mediaserver is the one adapter for Jellyfin and Emby: it tells
// whether a title is in the library (by IMDb id) and counts films and shows.
// The two servers differ only in auth (jellyfin.go).
package mediaserver

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/bchoor/marquee/server/internal/config"
)

// Kind names a server flavour.
type Kind string

const (
	Jellyfin Kind = "jellyfin"
	Emby     Kind = "emby"
)

// Error is a media-server failure whose text is safe to show a client
// (it carries no URL and no key).
type Error struct {
	Server Kind
	Reason string
}

func (e *Error) Error() string { return string(e.Server) + " " + e.Reason }

const (
	indexTTL     = 10 * time.Minute
	indexMissTTL = time.Minute // a title not found re-reads the index when it is older than this
)

type entry struct{ id, typ string }

// Client talks to one server.
type Client struct {
	kind   Kind
	base   string // API base
	pub    string // base put in stream URLs
	key    string
	userID string
	hc     *http.Client
	log    *slog.Logger
	up     atomic.Bool

	mu        sync.Mutex // guards idx and idxAt only; never held across I/O
	idx       map[string][]entry
	idxAt     time.Time
	rebuildMu sync.Mutex // one index rebuild at a time
}

func newClient(kind Kind, s config.Server, log *slog.Logger) *Client {
	return &Client{
		kind: kind, base: s.URL, pub: s.PublicURL, key: s.APIKey, userID: s.UserID,
		hc:  &http.Client{Timeout: 25 * time.Second},
		log: log,
	}
}

// Library is the set of configured servers.
type Library struct {
	clients []*Client
	log     *slog.Logger
}

// New returns nil when neither Jellyfin nor Emby is configured.
func New(c config.Config, log *slog.Logger) *Library {
	if log == nil {
		log = slog.Default()
	}
	l := &Library{log: log}
	if c.Jellyfin.Configured() {
		l.clients = append(l.clients, newClient(Jellyfin, c.Jellyfin, log))
	}
	if c.Emby.Configured() {
		l.clients = append(l.clients, newClient(Emby, c.Emby, log))
	}
	if len(l.clients) == 0 {
		return nil
	}
	return l
}

func (l *Library) client(k Kind) *Client {
	if l == nil {
		return nil
	}
	for _, c := range l.clients {
		if c.kind == k {
			return c
		}
	}
	return nil
}

// Probe asks every server for its system info once and records the result.
func (l *Library) Probe(ctx context.Context) {
	for _, c := range l.clients {
		ctx2, cancel := context.WithTimeout(ctx, 8*time.Second)
		_, err := c.get(ctx2, "/System/Info", nil, 1<<20)
		cancel()
		if err != nil {
			c.log.Warn("media server probe failed", "server", c.kind, "host", hostOf(c.base), "err", err)
			continue
		}
		c.log.Info("media server probe ok", "server", c.kind, "host", hostOf(c.base))
	}
}

// ---- requests ----

func hostOf(raw string) string {
	u, err := url.Parse(raw)
	if err != nil {
		return ""
	}
	return u.Host
}

// clean drops the URL that net/http puts in its errors (it can hold a key).
func clean(err error) string {
	var ue *url.Error
	if errors.As(err, &ue) {
		err = ue.Err
	}
	var ne net.Error
	if errors.As(err, &ne) && ne.Timeout() {
		return "timed out"
	}
	return err.Error()
}

// get fetches base+path with auth. It returns *Error for anything that is not
// a 2xx answer, and a nil-safe body of at most max bytes.
func (c *Client) get(ctx context.Context, path string, q url.Values, max int64) ([]byte, error) {
	u := c.base + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, &Error{c.kind, "has a bad URL"}
	}
	c.auth(req)
	req.Header.Set("Accept", "*/*")
	resp, err := c.hc.Do(req)
	if err != nil {
		c.up.Store(false)
		c.log.Warn("media server request failed", "server", c.kind, "host", hostOf(c.base), "cause", clean(err))
		return nil, &Error{c.kind, "unreachable"}
	}
	defer resp.Body.Close()
	c.up.Store(true)
	switch {
	case resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden:
		c.up.Store(false)
		return nil, &Error{c.kind, "rejected the API key"}
	case resp.StatusCode == http.StatusNotFound:
		return nil, &notFound{}
	case resp.StatusCode >= 500:
		c.up.Store(false)
		return nil, &Error{c.kind, "returned HTTP " + strconv.Itoa(resp.StatusCode)}
	case resp.StatusCode >= 300:
		return nil, &Error{c.kind, "returned HTTP " + strconv.Itoa(resp.StatusCode)}
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, max+1))
	if err != nil {
		c.up.Store(false)
		return nil, &Error{c.kind, "unreachable"}
	}
	if int64(len(b)) > max {
		return nil, &Error{c.kind, "sent too large an answer"}
	}
	return b, nil
}

type notFound struct{}

func (*notFound) Error() string { return "not found" }

func (c *Client) getJSON(ctx context.Context, path string, q url.Values, v any) error {
	b, err := c.get(ctx, path, q, 64<<20)
	if err != nil {
		var nf *notFound
		if errors.As(err, &nf) {
			return &Error{c.kind, "returned HTTP 404"}
		}
		return err
	}
	if err := json.Unmarshal(b, v); err != nil {
		return &Error{c.kind, "sent an unreadable answer"}
	}
	return nil
}

// ---- library index and streams ----

type itemDTO struct {
	ID          string            `json:"Id"`
	Type        string            `json:"Type"`
	Name        string            `json:"Name"`
	Path        string            `json:"Path"`
	IndexNumber *int              `json:"IndexNumber"`
	ParentIndex *int              `json:"ParentIndexNumber"`
	ProviderIDs map[string]string `json:"ProviderIds"`
}

type itemsDTO struct {
	Items []itemDTO `json:"Items"`
}

func (c *Client) userQ(q url.Values) url.Values {
	if c.userID != "" {
		q.Set("UserId", c.userID)
	}
	return q
}

func imdbOf(it itemDTO) string {
	for k, v := range it.ProviderIDs {
		if strings.EqualFold(k, "imdb") {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

// lookup returns the library entries for one IMDb id. The index is read again
// after indexTTL, and once more when a title is missing and the index is older
// than indexMissTTL (a film added a moment ago). The index is replaced whole
// (copy-on-swap) and the lock is never held during the /Items fetch.
func (c *Client) lookup(ctx context.Context, imdb string) ([]entry, error) {
	idx, at := c.snapshot()
	age := time.Since(at)
	stale := idx == nil || age > indexTTL
	if !stale && age > indexMissTTL {
		_, found := idx[imdb]
		stale = !found
	}
	if stale {
		if err := c.refresh(ctx, at); err != nil {
			return nil, err
		}
		idx, _ = c.snapshot()
	}
	return idx[imdb], nil
}

func (c *Client) snapshot() (map[string][]entry, time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.idx, c.idxAt
}

// refresh rebuilds the index unless another caller already did while this one
// waited its turn (seen is the index time this caller found stale).
func (c *Client) refresh(ctx context.Context, seen time.Time) error {
	c.rebuildMu.Lock()
	defer c.rebuildMu.Unlock()
	if _, at := c.snapshot(); !at.Equal(seen) {
		return nil
	}
	m, err := c.fetchIndex(ctx)
	if err != nil {
		return err
	}
	c.mu.Lock()
	c.idx, c.idxAt = m, time.Now()
	c.mu.Unlock()
	return nil
}

func (c *Client) fetchIndex(ctx context.Context) (map[string][]entry, error) {
	var r itemsDTO
	q := c.userQ(url.Values{
		"Recursive":        {"true"},
		"IncludeItemTypes": {"Movie,Series"},
		"Fields":           {"ProviderIds"},
		"EnableImages":     {"false"},
		"EnableUserData":   {"false"},
	})
	if err := c.getJSON(ctx, "/Items", q, &r); err != nil {
		return nil, err
	}
	m := map[string][]entry{}
	for _, it := range r.Items {
		if imdb := imdbOf(it); strings.HasPrefix(imdb, "tt") {
			m[imdb] = append(m[imdb], entry{it.ID, it.Type})
		}
	}
	return m, nil
}

func kindName(k Kind) string {
	if k == Emby {
		return "Emby"
	}
	return "Jellyfin"
}

// Has reports whether any configured server holds the title (by IMDb id).
// A server that can't be read counts as not having it.
func (l *Library) Has(ctx context.Context, imdb string) bool {
	if l == nil || !strings.HasPrefix(imdb, "tt") {
		return false
	}
	for _, c := range l.clients {
		if e, err := c.lookup(ctx, imdb); err == nil && len(e) > 0 {
			return true
		}
	}
	return false
}

// Counts are a server's film and show totals, for the admin page.
type Counts struct {
	Server string `json:"server"`
	Movies int    `json:"movies"`
	Shows  int    `json:"shows"`
}

// Counts asks each server for its totals; a server that does not answer is left out.
func (l *Library) Counts(ctx context.Context) []Counts {
	out := []Counts{}
	if l == nil {
		return out
	}
	for _, c := range l.clients {
		var v struct {
			MovieCount  int `json:"MovieCount"`
			SeriesCount int `json:"SeriesCount"`
		}
		if err := c.getJSON(ctx, "/Items/Counts", c.userQ(url.Values{}), &v); err != nil {
			continue
		}
		out = append(out, Counts{Server: kindName(c.kind), Movies: v.MovieCount, Shows: v.SeriesCount})
	}
	return out
}
