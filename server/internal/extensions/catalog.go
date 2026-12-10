package extensions

// Catalogs: JSON lists of extensions somebody publishes (the shape is in
// docs/extensions.md, "Browse"). The admin page's Browse tab fetches each one,
// merges them and marks what this server already has.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

// DefaultCatalog is the one used until the admin page changes the list.
const DefaultCatalog = "https://raw.githubusercontent.com/bchoor/marquee-extensions/main/catalog.json"

// CatalogRef is a catalog's address and the optional token for a private repo.
type CatalogRef struct {
	URL   string `json:"url"`
	Token string `json:"token,omitempty"`
}

// githubHost says whether a download token may go to u: GitHub over https only.
func githubHost(u *url.URL) bool {
	h := u.Hostname()
	return u.Scheme == "https" && (h == "github.com" || strings.HasSuffix(h, ".github.com") ||
		h == "githubusercontent.com" || strings.HasSuffix(h, ".githubusercontent.com"))
}

// ValidCatalogURL checks an address the admin typed.
func ValidCatalogURL(raw string) (string, error) {
	raw = strings.TrimSpace(raw)
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || u.User != nil {
		return "", errors.New("a catalog address must start with http:// or https://, with no login in it")
	}
	return raw, nil
}

type catalogEntry struct {
	ID            string            `json:"id"`
	Name          string            `json:"name"`
	Description   string            `json:"description"`
	Version       string            `json:"version,omitempty"`
	Kinds         []string          `json:"kinds"`
	Capabilities  []string          `json:"capabilities"`
	Send          bool              `json:"send"`
	Source        map[string]string `json:"source,omitempty"`
	Env           []string          `json:"env,omitempty"`
	DefaultListen string            `json:"default_listen,omitempty"`
	Run           map[string]string `json:"run,omitempty"`
	Wasm          string            `json:"wasm,omitempty"` // a .wasm URL: installed here, no service to run
}

// BrowseItem is one catalog extension and what this server knows of it.
type BrowseItem struct {
	catalogEntry
	Catalog          string `json:"catalog"` // the catalog's host
	Installed        bool   `json:"installed"`
	Up               bool   `json:"up"`
	InstalledKind    string `json:"installed_kind,omitempty"`
	InstalledVersion string `json:"installed_version,omitempty"`
}

// CatalogReport says how one catalog answered.
type CatalogReport struct {
	URL   string `json:"url"`
	Host  string `json:"host"`
	OK    bool   `json:"ok"`
	Error string `json:"error,omitempty"`
	Count int    `json:"count"`
}

// BrowseResult is GET /admin/extensions/browse.
type BrowseResult struct {
	Catalogs   []CatalogReport `json:"catalogs"`
	Extensions []BrowseItem    `json:"extensions"`
}

func (h *Host) fetchCatalog(ctx context.Context, ref CatalogRef) ([]catalogEntry, error) {
	u, err := url.Parse(ref.URL)
	if err != nil {
		return nil, errors.New("not a URL")
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, ref.URL, nil)
	if err != nil {
		return nil, errors.New("not a URL")
	}
	req.Header.Set("Accept", "application/json")
	if ref.Token != "" && githubHost(u) { // the token goes to GitHub only
		req.Header.Set("Authorization", "Bearer "+ref.Token)
	}
	resp, err := (&http.Client{Timeout: 10 * time.Second}).Do(req)
	if err != nil {
		return nil, errors.New("no answer from " + u.Hostname()) // the error text holds the URL
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("%s answered %d", u.Hostname(), resp.StatusCode)
	}
	var c struct {
		API        int            `json:"api"`
		Extensions []catalogEntry `json:"extensions"`
		Legacy     []catalogEntry `json:"plugins"` // catalogs written before the rename; read for one more release
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 2<<20)).Decode(&c); err != nil {
		return nil, errors.New("not a catalog (invalid JSON)")
	}
	if c.API != 1 {
		return nil, fmt.Errorf("catalog speaks api %d, host speaks 1", c.API)
	}
	if len(c.Extensions) == 0 {
		return c.Legacy, nil
	}
	return c.Extensions, nil
}

// Browse fetches every catalog at once and merges them: the first catalog to
// list an id wins. One that fails is reported and the rest still show.
func (h *Host) Browse(ctx context.Context, refs []CatalogRef) *BrowseResult {
	type got struct {
		es  []catalogEntry
		err error
	}
	res := make([]got, len(refs))
	var wg sync.WaitGroup
	for i, r := range refs {
		wg.Add(1)
		go func() {
			defer wg.Done()
			res[i].es, res[i].err = h.fetchCatalog(ctx, r)
		}()
	}
	wg.Wait()
	out := &BrowseResult{Catalogs: []CatalogReport{}, Extensions: []BrowseItem{}}
	status := map[string]Status{}
	for _, s := range h.List() {
		status[s.ID] = s
	}
	seen := map[string]bool{}
	for i, r := range refs {
		host := ""
		if u, err := url.Parse(r.URL); err == nil {
			host = u.Hostname()
		}
		rep := CatalogReport{URL: r.URL, Host: host, OK: res[i].err == nil}
		if res[i].err != nil {
			rep.Error = res[i].err.Error()
			h.log.Warn("extension catalog", "host", host, "err", rep.Error)
		}
		for _, e := range res[i].es {
			if !idRE.MatchString(e.ID) || seen[e.ID] {
				continue
			}
			if e.Wasm != "" {
				if u, err := url.Parse(e.Wasm); err != nil || (u.Scheme != "https" && u.Scheme != "http") {
					e.Wasm = ""
				}
			}
			seen[e.ID] = true
			rep.Count++
			it := BrowseItem{catalogEntry: e, Catalog: host}
			if s, ok := status[e.ID]; ok {
				it.Installed, it.Up, it.InstalledKind = true, s.Up, s.Kind
				if s.Manifest != nil {
					it.InstalledVersion = s.Manifest.Version
				}
			}
			out.Extensions = append(out.Extensions, it)
		}
		out.Catalogs = append(out.Catalogs, rep)
	}
	return out
}
