// Package clouddl reads how far clouddl has got with the swarms on the
// account: a "download first" source that the TV asked swarmio to play is
// added to clouddl, and the TV shows its progress until it can play.
package clouddl

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"time"
)

// Status is one swarm as the TV shows it.
type Status struct {
	Hash    string  `json:"hash"`
	State   string  `json:"state"`   // clouddl's download_state: downloading, stalled, metaDL, cached, completed, …
	Percent float64 `json:"percent"` // 0 to 100
	Speed   int64   `json:"speed"`   // bytes a second
	Size    int64   `json:"size"`    // bytes
	Done    int64   `json:"done"`    // bytes downloaded
	ETA     int64   `json:"eta"`     // seconds, 0 when not known
	Ready   bool    `json:"ready"`   // downloaded and present: plays now
	Seeds   int     `json:"seeds"`
}

// Client asks clouddl; nil when no key is set.
type Client struct {
	base, key string
	http      *http.Client
	log       *slog.Logger

	mu   sync.Mutex
	at   time.Time
	list map[string]Status
}

// New returns nil when key is empty.
func New(base, key string, log *slog.Logger) *Client {
	if key == "" {
		return nil
	}
	if base == "" {
		base = "https://api.clouddl.app"
	}
	return &Client{base: strings.TrimRight(base, "/"), key: key, http: &http.Client{Timeout: 15 * time.Second}, log: log}
}

// Up reports whether a key is set.
func (c *Client) Up() bool { return c != nil }

// listFor is how long one read of the account's list serves every TV.
const listFor = 3 * time.Second

// Statuses returns the given hashes (lower case) that are on the account.
// A hash clouddl doesn't have is left out.
func (c *Client) Statuses(ctx context.Context, hashes []string) (map[string]Status, error) {
	all, err := c.all(ctx)
	if err != nil {
		return nil, err
	}
	out := map[string]Status{}
	for _, h := range hashes {
		if s, ok := all[strings.ToLower(h)]; ok {
			out[s.Hash] = s
		}
	}
	return out, nil
}

func (c *Client) all(ctx context.Context) (map[string]Status, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.list != nil && time.Since(c.at) < listFor {
		return c.list, nil
	}
	req, err := http.NewRequestWithContext(ctx, "GET", c.base+"/v1/api/swarms/mylist?bypass_cache=true", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+c.key)
	res, err := c.http.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("clouddl mylist: HTTP %d", res.StatusCode)
	}
	var body struct {
		Success bool `json:"success"`
		Data    []struct {
			Hash             string  `json:"hash"`
			DownloadState    string  `json:"download_state"`
			Progress         float64 `json:"progress"`
			DownloadSpeed    int64   `json:"download_speed"`
			Size             int64   `json:"size"`
			ETA              int64   `json:"eta"`
			Seeds            int     `json:"seeds"`
			DownloadPresent  bool    `json:"download_present"`
			DownloadFinished bool    `json:"download_finished"`
		} `json:"data"`
	}
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		return nil, err
	}
	if !body.Success && body.Data == nil {
		return nil, errors.New("clouddl mylist: not successful")
	}
	list := map[string]Status{}
	for _, t := range body.Data {
		h := strings.ToLower(t.Hash)
		if h == "" {
			continue
		}
		// progress is a fraction (0.42); guard against a percentage
		p := t.Progress * 100
		if t.Progress > 1 {
			p = t.Progress
		}
		ready := t.DownloadFinished && t.DownloadPresent
		if ready {
			p = 100
		}
		if p > 100 {
			p = 100
		}
		list[h] = Status{
			Hash: h, State: t.DownloadState, Percent: p, Speed: t.DownloadSpeed, Size: t.Size,
			Done: int64(float64(t.Size) * p / 100), ETA: t.ETA, Ready: ready, Seeds: t.Seeds,
		}
	}
	c.list, c.at = list, time.Now()
	return list, nil
}
