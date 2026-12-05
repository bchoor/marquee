// Package torbox reads how far TorBox has got with the torrents on the
// account: a "download first" source that the TV asked Torrentio to play is
// added to TorBox, and the TV shows its progress until it can play.
package torbox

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

// Status is one torrent as the TV shows it.
type Status struct {
	Hash    string  `json:"hash"`
	State   string  `json:"state"`   // TorBox's download_state: downloading, stalled, metaDL, cached, completed, …
	Percent float64 `json:"percent"` // 0 to 100
	Speed   int64   `json:"speed"`   // bytes a second
	Size    int64   `json:"size"`    // bytes
	Done    int64   `json:"done"`    // bytes downloaded
	ETA     int64   `json:"eta"`     // seconds, 0 when not known
	Ready   bool    `json:"ready"`   // downloaded and present: plays now
	Seeds   int     `json:"seeds"`
	Peers   int     `json:"peers"`
	// CancelIn is how many seconds are left before a torrent without seeds is
	// deleted; only set while it has none (the TV's "cancelling in N min").
	CancelIn *int64 `json:"cancelIn,omitempty"`
	id       int64
}

// NoSeedAfter is how long a torrent nobody seeds may sit on the account
// before it is deleted (Bikram, 2026-12-05: "cancel those when there aren't
// any seeds"). 10 minutes, because TorBox can show 0 seeds for a while after
// it takes a new torrent (Bikram, 2026-12-05: "there's a latency"). The count
// starts when a TV first asks about it with 0 seeds. TORBOX_NOSEED_AFTER
// overrides it (tests).
var NoSeedAfter = 10 * time.Minute

func (s Status) noSeeds() bool {
	return !s.Ready && s.Seeds == 0 && s.State != "cached" && s.State != "completed"
}

// Client asks TorBox; nil when no key is set.
type Client struct {
	base, key string
	http      *http.Client
	log       *slog.Logger

	mu   sync.Mutex
	at   time.Time
	list map[string]Status
	zero map[string]time.Time // when each asked-about torrent was first seen with 0 seeds
}

// New returns nil when key is empty.
func New(base, key string, log *slog.Logger) *Client {
	if key == "" {
		return nil
	}
	if base == "" {
		base = "https://api.torbox.app"
	}
	return &Client{base: strings.TrimRight(base, "/"), key: key, http: &http.Client{Timeout: 15 * time.Second}, log: log}
}

// Up reports whether a key is set.
func (c *Client) Up() bool { return c != nil }

// listFor is how long one read of the account's list serves every TV.
const listFor = 3 * time.Second

// Statuses returns the given hashes (lower case) that are on the account.
// A hash TorBox doesn't have is left out.
func (c *Client) Statuses(ctx context.Context, hashes []string) (map[string]Status, error) {
	all, err := c.all(ctx)
	if err != nil {
		return nil, err
	}
	out := map[string]Status{}
	for _, h := range hashes {
		if s, ok := all[strings.ToLower(h)]; ok {
			gone, left := c.cancelIfSeedless(s)
			if gone {
				continue // deleted: the TV sees it as not on TorBox (DOWNLOAD FIRST again)
			}
			if s.noSeeds() {
				secs := int64(left.Round(time.Second) / time.Second)
				s.CancelIn = &secs
			}
			out[s.Hash] = s
		}
	}
	return out, nil
}

// cancelIfSeedless deletes a torrent that has had 0 seeds for NoSeedAfter.
// When it is kept, left is the time before that happens.
func (c *Client) cancelIfSeedless(s Status) (gone bool, left time.Duration) {
	c.mu.Lock()
	if c.zero == nil {
		c.zero = map[string]time.Time{}
	}
	if !s.noSeeds() {
		delete(c.zero, s.Hash)
		c.mu.Unlock()
		return false, 0
	}
	first, ok := c.zero[s.Hash]
	if !ok {
		c.zero[s.Hash] = time.Now()
		c.mu.Unlock()
		return false, NoSeedAfter
	}
	c.mu.Unlock()
	if left = NoSeedAfter - time.Since(first); left > 0 || s.id == 0 {
		return false, max(left, 0)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	if err := c.delete(ctx, s.id); err != nil {
		c.log.Warn("torbox: cancel without seeds failed", "hash", s.Hash, "err", err)
		return false, 0
	}
	c.log.Info("torbox: cancelled, no seeds", "hash", s.Hash, "after", time.Since(first).Round(time.Second).String())
	c.mu.Lock()
	delete(c.zero, s.Hash)
	delete(c.list, s.Hash)
	c.mu.Unlock()
	return true, 0
}

func (c *Client) delete(ctx context.Context, id int64) error {
	b, _ := json.Marshal(map[string]any{"torrent_id": id, "operation": "delete"})
	req, err := http.NewRequestWithContext(ctx, "POST", c.base+"/v1/api/torrents/controltorrent", strings.NewReader(string(b)))
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+c.key)
	req.Header.Set("Content-Type", "application/json")
	res, err := c.http.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("controltorrent: HTTP %d", res.StatusCode)
	}
	return nil
}

func (c *Client) all(ctx context.Context) (map[string]Status, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.list != nil && time.Since(c.at) < listFor {
		return c.list, nil
	}
	req, err := http.NewRequestWithContext(ctx, "GET", c.base+"/v1/api/torrents/mylist?bypass_cache=true", nil)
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
		return nil, fmt.Errorf("torbox mylist: HTTP %d", res.StatusCode)
	}
	var body struct {
		Success bool `json:"success"`
		Data    []struct {
			ID               int64   `json:"id"`
			Hash             string  `json:"hash"`
			DownloadState    string  `json:"download_state"`
			Progress         float64 `json:"progress"`
			DownloadSpeed    int64   `json:"download_speed"`
			Size             int64   `json:"size"`
			ETA              int64   `json:"eta"`
			Seeds            int     `json:"seeds"`
			Peers            int     `json:"peers"`
			DownloadPresent  bool    `json:"download_present"`
			DownloadFinished bool    `json:"download_finished"`
		} `json:"data"`
	}
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		return nil, err
	}
	if !body.Success && body.Data == nil {
		return nil, errors.New("torbox mylist: not successful")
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
			Done: int64(float64(t.Size) * p / 100), ETA: t.ETA, Ready: ready, Seeds: t.Seeds, Peers: t.Peers, id: t.ID,
		}
	}
	c.list, c.at = list, time.Now()
	return list, nil
}

// Cancel deletes the torrent with this hash from the account. found is false
// when the account doesn't hold it.
func (c *Client) Cancel(ctx context.Context, hash string) (found bool, err error) {
	c.mu.Lock()
	c.list = nil // read the account afresh: the id must be current
	c.mu.Unlock()
	all, err := c.all(ctx)
	if err != nil {
		return false, err
	}
	s, ok := all[strings.ToLower(hash)]
	if !ok || s.id == 0 {
		return false, nil
	}
	if err := c.delete(ctx, s.id); err != nil {
		return true, err
	}
	c.mu.Lock()
	delete(c.list, s.Hash)
	delete(c.zero, s.Hash)
	c.mu.Unlock()
	return true, nil
}
