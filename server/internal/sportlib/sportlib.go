// Package sportlib talks to sportlib for sports replay downloads (Bikram,
// 2026-12-07: "sportlib on home-server"). The TV names an event the way
// SerioussportSync does (league prefix, day, name); this package finds
// sportlib's own event for it, lists that event's releases from every indexer
// (ranked like films), grabs one exact release and reads the queue. sportlib
// owns the download clients and imports into the Sports library. The API key
// goes in a header and is never logged; release links are never logged.
package sportlib

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/bchoor/marquee/server/internal/movielib"
)

// Client is one sportlib server.
type Client struct {
	base, key string
	http      *http.Client
	slow      *http.Client
	log       *slog.Logger

	mu sync.Mutex
	// the last search's releases, as sportlib gave them, by event and guid: a grab
	// sends one back whole, as sportlib's own UI does
	found map[int]map[string]json.RawMessage
	at    map[int]time.Time
}

// New returns nil when url or key is empty, so callers can treat nil as off.
func New(base, key string, log *slog.Logger) *Client {
	if base == "" || key == "" {
		return nil
	}
	return &Client{
		base: strings.TrimRight(base, "/"), key: key, log: log,
		http:  &http.Client{Timeout: 20 * time.Second},
		slow:  &http.Client{Timeout: 150 * time.Second},
		found: map[int]map[string]json.RawMessage{}, at: map[int]time.Time{},
	}
}

// Up reports whether the client is configured.
func (c *Client) Up() bool { return c != nil }

// Error carries sportlib's own reason when it gives one.
type Error struct {
	Status int
	Msg    string
}

func (e *Error) Error() string { return e.Msg }

func (c *Client) call(ctx context.Context, method, path string, body, out any, slow bool) error {
	var rd io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		rd = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, c.base+"/api"+path, rd)
	if err != nil {
		return err
	}
	req.Header.Set("X-Api-Key", c.key)
	req.Header.Set("Accept", "application/json")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	h := c.http
	if slow {
		h = c.slow
	}
	resp, err := h.Do(req)
	if err != nil {
		return &Error{502, "sportlib did not answer"}
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	if resp.StatusCode == http.StatusUnauthorized {
		return &Error{502, "sportlib rejected the API key"}
	}
	if resp.StatusCode >= 300 {
		return &Error{502, "sportlib: " + reason(data, resp.StatusCode)}
	}
	if out == nil || len(bytes.TrimSpace(data)) == 0 {
		return nil
	}
	return json.Unmarshal(data, out)
}

func reason(data []byte, status int) string {
	var one struct {
		Message string `json:"message"`
		Error   string `json:"error"`
	}
	if json.Unmarshal(data, &one) == nil {
		if one.Message != "" {
			return one.Message
		}
		if one.Error != "" {
			return one.Error
		}
	}
	if s := strings.TrimSpace(string(data)); s != "" && len(s) < 200 && !strings.HasPrefix(s, "<") {
		return strings.Trim(s, `"`)
	}
	return fmt.Sprintf("answered %d", status)
}

// Event is the part of sportlib's event we use.
type Event struct {
	ID        int    `json:"id"`
	Title     string `json:"title"`
	League    string `json:"leagueName"`
	LeagueID  int    `json:"leagueId"`
	EventDate string `json:"eventDate"`
	HasFile   bool   `json:"hasFile"`
	// FilePath is where sportlib imported it ("/data/sports/…"); Jellyfin sees the same path
	FilePath string `json:"filePath"`
}

// leagueNames: SerioussportSync's id prefix to sportlib's league name.
var leagueNames = map[string]string{"f1": "Formula 1", "ufc": "UFC", "motogp": "MotoGP"}

// Find returns sportlib's event for a SerioussportSync event: the league its
// prefix names, held within a day and a half of [day], whose title shares the
// most words with [name] ("Abu Dhabi Grand Prix" finds "Abu Dhabi Grand Prix -
// Race"). A race beats the other sessions on the same weekend.
func (c *Client) Find(ctx context.Context, prefix, day, name string) (Event, error) {
	when, err := time.Parse("2006-01-02", day)
	if err != nil {
		return Event{}, &Error{400, "day must be YYYY-MM-DD"}
	}
	var leagues []struct {
		ID   int    `json:"id"`
		Name string `json:"name"`
	}
	if err := c.call(ctx, "GET", "/leagues", nil, &leagues, false); err != nil {
		return Event{}, err
	}
	want := leagueNames[strings.ToLower(prefix)]
	if want == "" {
		want = prefix
	}
	league := 0
	for _, l := range leagues {
		if strings.EqualFold(l.Name, want) {
			league = l.ID
		}
	}
	if league == 0 {
		return Event{}, &Error{404, "sportlib doesn't follow " + want}
	}
	words := tokens(name)
	best, bestScore := Event{}, -1.0
	for _, season := range []int{when.Year(), when.Year() - 1} {
		for page := 1; page <= 10; page++ {
			var p struct {
				TotalPages int     `json:"totalPages"`
				Records    []Event `json:"records"`
			}
			path := fmt.Sprintf("/leagues/%d/events?season=%d&pageSize=100&page=%d", league, season, page)
			if err := c.call(ctx, "GET", path, nil, &p, false); err != nil {
				return Event{}, err
			}
			for _, e := range p.Records {
				t, err := time.Parse(time.RFC3339, e.EventDate)
				if err != nil {
					continue
				}
				gap := t.Sub(when.Add(12 * time.Hour))
				if gap < -36*time.Hour || gap > 36*time.Hour {
					continue
				}
				score := overlap(words, tokens(e.Title))
				if strings.HasSuffix(strings.ToLower(e.Title), "- race") || strings.Contains(strings.ToLower(e.Title), "main card") {
					score += 0.5
				}
				if score > bestScore {
					best, bestScore = e, score
				}
			}
			if page >= p.TotalPages {
				break
			}
		}
		if bestScore > 0 {
			break
		}
	}
	if bestScore <= 0 {
		return Event{}, &Error{404, "sportlib has no " + want + " event on " + day}
	}
	return best, nil
}

func tokens(s string) map[string]bool {
	out := map[string]bool{}
	for _, w := range strings.FieldsFunc(strings.ToLower(s), func(r rune) bool { return !(r >= 'a' && r <= 'z' || r >= '0' && r <= '9') }) {
		if len(w) > 1 && w != "the" && w != "of" {
			out[w] = true
		}
	}
	return out
}

func overlap(a, b map[string]bool) float64 {
	n := 0.0
	for w := range a {
		if b[w] {
			n++
		}
	}
	return n
}

// generic: words every event of a league shares, so they say nothing about which one
var generic = map[string]bool{"grand": true, "prix": true, "gp": true, "race": true, "formula": true, "f1": true,
	"ufc": true, "main": true, "card": true, "prelims": true, "early": true, "fight": true, "night": true, "vs": true,
	"motogp": true, "and": true}

// sessions: an F1/MotoGP weekend's other sessions, never "the race"
var sessions = []string{"qualifying", "quali", "sprint", "practice", "fp1", "fp2", "fp3", "shootout", "warmup"}

// matcher says whether a release title is of the event: its year (when the title
// names one), the event's own words (the place, or a UFC card's number), and for a
// race, no other session of the weekend.
func matcher(ev Event) func(string) bool {
	year := ""
	if len(ev.EventDate) >= 4 {
		year = ev.EventDate[:4]
	}
	var nums, words []string
	for w := range tokens(ev.Title) {
		if generic[w] || (len(w) == 4 && strings.HasPrefix(w, "20")) {
			continue
		}
		if strings.Trim(w, "0123456789") == "" {
			nums = append(nums, w)
		} else {
			words = append(words, w)
		}
	}
	// a UFC card is named by its number; its fighters' names vary between releases
	need := words
	if len(nums) > 0 {
		need = nums
	}
	t := strings.ToLower(ev.Title)
	race := strings.HasSuffix(t, "race") || strings.Contains(t, "- race")
	return func(title string) bool {
		tk := tokens(title)
		flat := strings.Map(func(r rune) rune {
			if r >= 'a' && r <= 'z' || r >= '0' && r <= '9' {
				return r
			}
			return -1
		}, strings.ToLower(title))
		for w := range tk {
			if len(w) == 4 && strings.HasPrefix(w, "20") && year != "" && w != year {
				return false
			}
		}
		for _, w := range need {
			// "AbuDhabi" and "Abu.Dhabi" both name Abu Dhabi
			if !tk[w] && !strings.Contains(flat, w) {
				return false
			}
		}
		if race {
			for _, s := range sessions {
				if strings.Contains(flat, s) {
					return false
				}
			}
		}
		return true
	}
}

// Get reads one event (whether it has its file yet).
func (c *Client) Get(ctx context.Context, id int) (Event, error) {
	var e Event
	err := c.call(ctx, "GET", "/events/"+strconv.Itoa(id), nil, &e, false)
	return e, err
}

// Releases searches every indexer for the event and returns its releases,
// ranked the way films' are. Releases sportlib would not take are left out.
func (c *Client) Releases(ctx context.Context, eventID int) ([]movielib.Release, error) {
	var res struct {
		Results []json.RawMessage `json:"results"`
	}
	if err := c.call(ctx, "POST", fmt.Sprintf("/event/%d/search", eventID), map[string]any{}, &res, true); err != nil {
		return nil, err
	}
	// sportlib's search returns the whole season (live check 2026-12-07: 594 for
	// the Qatar race, the top one Brazil's), so only releases of this event stay
	ev, err := c.Get(ctx, eventID)
	if err != nil {
		return nil, err
	}
	match := matcher(ev)
	keep := map[string]json.RawMessage{}
	out := make([]movielib.Release, 0, len(res.Results))
	for _, raw := range res.Results {
		var r struct {
			GUID        string   `json:"guid"`
			Title       string   `json:"title"`
			Indexer     string   `json:"indexer"`
			IndexerID   int      `json:"indexerId"`
			Protocol    string   `json:"protocol"`
			Size        int64    `json:"size"`
			Seeders     *int     `json:"seeders"`
			PublishDate string   `json:"publishDate"`
			Approved    *bool    `json:"approved"`
			Blocked     bool     `json:"isBlocklisted"`
			Rejections  []string `json:"rejections"`
		}
		if json.Unmarshal(raw, &r) != nil || r.GUID == "" || r.Blocked || !match(r.Title) {
			continue
		}
		rel := movielib.FromTitle(r.Title, r.Size)
		rel.GUID, rel.IndexerID, rel.Indexer, rel.Protocol = r.GUID, r.IndexerID, r.Indexer, strings.ToLower(r.Protocol)
		rel.Seeders = -1
		if r.Seeders != nil {
			rel.Seeders = *r.Seeders
		}
		if t, err := time.Parse(time.RFC3339, r.PublishDate); err == nil {
			rel.AgeDays = int(time.Since(t).Hours() / 24)
		}
		keep[r.GUID] = raw
		out = append(out, rel)
	}
	movielib.Rank(out)
	c.mu.Lock()
	c.found[eventID], c.at[eventID] = keep, time.Now()
	for id, t := range c.at {
		if time.Since(t) > time.Hour {
			delete(c.found, id)
			delete(c.at, id)
		}
	}
	c.mu.Unlock()
	return out, nil
}

// DownloadURL is the dlfile or swarm link sportlib's last search gave for a release
// ("" when that search is gone). It carries the indexer's key: never log it.
func (c *Client) DownloadURL(eventID int, guid string) string {
	c.mu.Lock()
	raw := c.found[eventID][guid]
	c.mu.Unlock()
	var r struct {
		DownloadURL string `json:"downloadUrl"`
	}
	_ = json.Unmarshal(raw, &r)
	return r.DownloadURL
}

// Grab sends one release from the last search for the event to sportlib's
// download client (sportlib takes the release back whole, plus the event).
func (c *Client) Grab(ctx context.Context, eventID int, guid string) error {
	c.mu.Lock()
	raw, ok := c.found[eventID][guid]
	c.mu.Unlock()
	if !ok {
		return &Error{410, "That search expired. Open Download again to search anew."}
	}
	var body map[string]any
	if err := json.Unmarshal(raw, &body); err != nil {
		return err
	}
	body["eventId"] = eventID
	return c.call(ctx, "POST", "/release/grab", body, nil, true)
}

// QueueItem is one download in sportlib's queue, shaped like movielib's for the TV.
type QueueItem struct {
	ID       int     `json:"id"`
	EventID  int     `json:"eventId"`
	Title    string  `json:"title"`
	Release  string  `json:"release"`
	Size     float64 `json:"size"`
	Left     float64 `json:"left"`
	Pct      int     `json:"pct"`
	TimeLeft string  `json:"timeLeft"`
	State    string  `json:"state"` // downloading | queued | importing | warning | done
	Client   string  `json:"client"`
	Protocol string  `json:"protocol"`
	Label    string  `json:"label"`
}

// Queue lists what sportlib is downloading now.
func (c *Client) Queue(ctx context.Context) ([]QueueItem, error) {
	var q []struct {
		ID      int `json:"id"`
		EventID int `json:"eventId"`
		Event   *struct {
			Title string `json:"title"`
		} `json:"event"`
		Title          string  `json:"title"`
		Status         int     `json:"status"`
		Size           float64 `json:"size"`
		Downloaded     float64 `json:"downloaded"`
		Progress       float64 `json:"progress"`
		TimeRemaining  *string `json:"timeRemaining"`
		Protocol       string  `json:"protocol"`
		DownloadClient *struct {
			Name string `json:"name"`
		} `json:"downloadClient"`
	}
	if err := c.call(ctx, "GET", "/queue", nil, &q, false); err != nil {
		return nil, err
	}
	out := make([]QueueItem, 0, len(q))
	for _, r := range q {
		it := QueueItem{ID: r.ID, EventID: r.EventID, Release: r.Title, Size: r.Size, Left: r.Size - r.Downloaded,
			Pct: int(r.Progress), Protocol: strings.ToLower(r.Protocol), Label: movielib.Label(r.Title, int64(r.Size))}
		if it.Left < 0 {
			it.Left = 0
		}
		if r.TimeRemaining != nil {
			it.TimeLeft = *r.TimeRemaining
		}
		if r.DownloadClient != nil {
			it.Client = r.DownloadClient.Name
		}
		it.Title = r.Title
		if r.Event != nil && r.Event.Title != "" {
			it.Title = r.Event.Title
		}
		// sportlib's states: 0 Queued, 1 Downloading, 2 Paused, 3 Completed, 4 Failed,
		// 5 Warning, 6 Importing, 7 Imported, 8 ImportPending, 9 ImportWarning
		switch r.Status {
		case 0, 2:
			it.State = "queued"
		case 1:
			it.State = "downloading"
		case 3, 6, 8:
			it.State = "importing"
		case 7:
			it.State = "done"
		default:
			it.State = "warning"
		}
		out = append(out, it)
	}
	return out, nil
}

// Cancel takes the event's download out of sportlib's queue (and its client).
func (c *Client) Cancel(ctx context.Context, eventID int) (bool, error) {
	q, err := c.Queue(ctx)
	if err != nil {
		return false, err
	}
	gone := false
	for _, it := range q {
		if it.EventID != eventID {
			continue
		}
		v := url.Values{"removeFromClient": {"true"}}
		if err := c.call(ctx, "DELETE", fmt.Sprintf("/queue/%d?%s", it.ID, v.Encode()), nil, nil, false); err != nil {
			return gone, err
		}
		gone = true
	}
	return gone, nil
}
