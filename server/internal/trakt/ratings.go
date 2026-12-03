package trakt

import (
	"context"
	"encoding/json"
	"net/http"
	"sync"
	"time"
)

// Thumbs up and thumbs down are Trakt ratings, so Trakt's recommendations use
// them: up is 10, down is 1. Ratings set on trakt.tv show too: 7 to 10 is up,
// 1 to 4 is down, 5 and 6 are neither.
const (
	rateUp     = 10
	rateDown   = 1
	ratingsTTL = 5 * time.Minute
)

type ratingsState struct {
	mu  sync.Mutex
	cur map[string]string // IMDb id -> "up" or "down"
	at  time.Time
}

// Thumb turns a 1-10 Trakt rating into "up", "down" or "".
func Thumb(r int) string {
	switch {
	case r >= 7:
		return "up"
	case r >= 1 && r <= 4:
		return "down"
	}
	return ""
}

// Ratings returns every rated film and show as IMDb id -> "up" or "down".
func (t *Trakt) Ratings(ctx context.Context) map[string]string {
	r := &t.rate
	r.mu.Lock()
	if r.cur != nil && time.Since(r.at) < ratingsTTL {
		out := copyMap(r.cur)
		r.mu.Unlock()
		return out
	}
	r.mu.Unlock()
	fresh, ok := t.loadRatings(ctx)
	r.mu.Lock()
	defer r.mu.Unlock()
	if ok {
		r.cur, r.at = fresh, time.Now()
	}
	if r.cur == nil {
		return map[string]string{}
	}
	return copyMap(r.cur)
}

func copyMap(m map[string]string) map[string]string {
	out := make(map[string]string, len(m))
	for k, v := range m {
		out[k] = v
	}
	return out
}

func (t *Trakt) loadRatings(ctx context.Context) (map[string]string, bool) {
	out := map[string]string{}
	for _, kind := range []string{"movies", "shows"} {
		a, err := t.user(ctx, http.MethodGet, "/sync/ratings/"+kind, nil)
		if err != nil || a.code != http.StatusOK {
			t.log.Warn("trakt: ratings load failed", "kind", kind, "status", a.code, "err", err)
			return nil, false
		}
		var list []struct {
			Rating int    `json:"rating"`
			Movie  *media `json:"movie"`
			Show   *media `json:"show"`
		}
		if json.Unmarshal(a.body, &list) != nil {
			return nil, false
		}
		for _, e := range list {
			m := e.Movie
			if m == nil {
				m = e.Show
			}
			if m == nil || m.IDs.IMDb == "" {
				continue
			}
			if th := Thumb(e.Rating); th != "" {
				out[m.IDs.IMDb] = th
			}
		}
	}
	return out, true
}

// Rate sets thumbs up ("up"), thumbs down ("down") or clears ("") the rating
// of a film or a whole show.
func (t *Trakt) Rate(ctx context.Context, m Mark) (int, error) {
	if !m.valid() || (m.Thumb != "up" && m.Thumb != "down" && m.Thumb != "") {
		return 0, ErrBad
	}
	item := map[string]any{"ids": map[string]string{"imdb": m.ID}}
	path := "/sync/ratings/remove"
	if m.Thumb != "" {
		path = "/sync/ratings"
		item["rating"] = rateUp
		if m.Thumb == "down" {
			item["rating"] = rateDown
		}
	}
	key := "movies"
	if m.Type == "series" {
		key = "shows"
	}
	a, err := t.user(ctx, http.MethodPost, path, map[string]any{key: []any{item}})
	if err == nil && a.code < 300 {
		r := &t.rate
		r.mu.Lock()
		if r.cur != nil {
			if m.Thumb == "" {
				delete(r.cur, m.ID)
			} else {
				r.cur[m.ID] = m.Thumb
			}
		}
		r.mu.Unlock()
		t.log.Info("trakt: rating set", "type", m.Type, "thumb", m.Thumb)
		// ratings feed the recommendations row
		t.Refresh()
	}
	return a.code, err
}
