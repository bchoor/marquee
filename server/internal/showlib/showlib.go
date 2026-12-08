// Package showlib talks to showlib for TV episode downloads (Bikram, 2026-12-08:
// "pick a release, like films"). The TV names an episode by its series' IMDb id,
// season and number; this package finds the series in showlib (adding it
// unmonitored, nothing downloads), finds the episode, lists its releases from
// every indexer ranked like films', grabs one exact release and reads the
// queue. showlib owns the download clients and imports into the TV library. The
// API key goes in a header and is never logged; release links are never logged.
package showlib

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/bchoor/marquee/server/internal/movielib"
)

// Client is one showlib server.
type Client struct {
	base, key string
	http      *http.Client
	slow      *http.Client
	log       *slog.Logger
}

// New returns nil when url or key is empty, so callers can treat nil as off.
func New(base, key string, log *slog.Logger) *Client {
	if base == "" || key == "" {
		return nil
	}
	return &Client{
		base: strings.TrimRight(base, "/"), key: key, log: log,
		http: &http.Client{Timeout: 20 * time.Second},
		// a release search asks every indexer live and can take a minute or more
		slow: &http.Client{Timeout: 150 * time.Second},
	}
}

// Up reports whether the client is configured.
func (c *Client) Up() bool { return c != nil }

// Error carries showlib's own reason when it gives one.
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
	req, err := http.NewRequestWithContext(ctx, method, c.base+"/api/v3"+path, rd)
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
		return &Error{502, "showlib did not answer"}
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	if resp.StatusCode == http.StatusUnauthorized {
		return &Error{502, "showlib rejected the API key"}
	}
	if resp.StatusCode >= 300 {
		return &Error{502, "showlib: " + reason(data, resp.StatusCode)}
	}
	if out == nil || len(bytes.TrimSpace(data)) == 0 {
		return nil
	}
	return json.Unmarshal(data, out)
}

// reason pulls showlib's message out of an error body: [{errorMessage}] or {message}.
func reason(data []byte, status int) string {
	var list []struct {
		ErrorMessage string `json:"errorMessage"`
	}
	if json.Unmarshal(data, &list) == nil && len(list) > 0 && list[0].ErrorMessage != "" {
		return list[0].ErrorMessage
	}
	var one struct {
		Message string `json:"message"`
	}
	if json.Unmarshal(data, &one) == nil && one.Message != "" {
		return one.Message
	}
	return fmt.Sprintf("answered %d", status)
}

// Episode is the part of showlib's episode we use.
type Episode struct {
	ID        int    `json:"id"`
	SeriesID  int    `json:"seriesId"`
	Season    int    `json:"seasonNumber"`
	Number    int    `json:"episodeNumber"`
	Title     string `json:"title"`
	HasFile   bool   `json:"hasFile"`
	Monitored bool   `json:"monitored"`
}

// Find returns showlib's episode for a series (an IMDb id "tt…" or a TVDB id by
// "tvdb:N"), season and episode number. A series showlib does not have yet is
// added unmonitored with no search, so nothing downloads until a release is picked.
func (c *Client) Find(ctx context.Context, imdb, tvdb string, season, number int) (Episode, error) {
	seriesID, err := c.ensureSeries(ctx, imdb, tvdb)
	if err != nil {
		return Episode{}, err
	}
	var eps []Episode
	if err := c.call(ctx, "GET", fmt.Sprintf("/episode?seriesId=%d", seriesID), nil, &eps, false); err != nil {
		return Episode{}, err
	}
	for _, e := range eps {
		if e.Season == season && e.Number == number {
			e.SeriesID = seriesID
			return e, nil
		}
	}
	return Episode{}, &Error{404, fmt.Sprintf("showlib has no S%02dE%02d for this series", season, number)}
}

// Get reads one episode (whether it has its file yet).
func (c *Client) Get(ctx context.Context, id int) (Episode, error) {
	var e Episode
	err := c.call(ctx, "GET", "/episode/"+strconv.Itoa(id), nil, &e, false)
	return e, err
}

// ensureSeries returns the series' showlib id, adding it unmonitored (no search,
// no episode monitored) when showlib does not have it. Profile and root folder
// are showlib's first ones.
func (c *Client) ensureSeries(ctx context.Context, imdb, tvdb string) (int, error) {
	term := ""
	switch {
	case imdb != "":
		term = "imdb:" + imdb
	case tvdb != "":
		term = "tvdb:" + tvdb
	default:
		return 0, &Error{400, "imdb or tvdb id required"}
	}
	var look []map[string]any
	if err := c.call(ctx, "GET", "/series/lookup?term="+urlEscape(term), nil, &look, false); err != nil {
		return 0, err
	}
	if len(look) == 0 {
		return 0, &Error{404, "showlib doesn't know this series"}
	}
	s := look[0]
	// a series already in showlib's library comes back from the lookup with its id
	if id, _ := s["id"].(float64); id > 0 {
		return int(id), nil
	}
	var profiles []struct {
		ID int `json:"id"`
	}
	if err := c.call(ctx, "GET", "/qualityprofile", nil, &profiles, false); err != nil {
		return 0, err
	}
	var roots []struct {
		Path string `json:"path"`
	}
	if err := c.call(ctx, "GET", "/rootfolder", nil, &roots, false); err != nil {
		return 0, err
	}
	if len(profiles) == 0 || len(roots) == 0 {
		return 0, &Error{502, "showlib has no quality profile or root folder"}
	}
	delete(s, "id")
	s["qualityProfileId"] = profiles[0].ID
	s["rootFolderPath"] = roots[0].Path
	s["monitored"] = false
	s["seasonFolder"] = true
	s["addOptions"] = map[string]any{"monitor": "none", "searchForMissingEpisodes": false, "searchForCutoffUnmetEpisodes": false}
	var added struct {
		ID int `json:"id"`
	}
	if err := c.call(ctx, "POST", "/series", s, &added, false); err != nil {
		return 0, err
	}
	if added.ID <= 0 {
		return 0, &Error{502, "showlib did not add the series"}
	}
	return added.ID, nil
}

func urlEscape(s string) string { return strings.NewReplacer(":", "%3A", " ", "%20").Replace(s) }

type rawRelease struct {
	GUID            string   `json:"guid"`
	IndexerID       int      `json:"indexerId"`
	Indexer         string   `json:"indexer"`
	Protocol        string   `json:"protocol"`
	Title           string   `json:"title"`
	Size            int64    `json:"size"`
	Seeders         *int     `json:"seeders"`
	Age             int      `json:"age"`
	FullSeason      bool     `json:"fullSeason"`
	Rejections      []string `json:"rejections"`
	DownloadAllowed *bool    `json:"downloadAllowed"`
}

// Releases lists the episode's releases from every indexer, ranked best first.
// Ones showlib cannot send, season packs (they would fetch the whole season),
// ones matched to another series or episode, and disc images are left out.
func (c *Client) Releases(ctx context.Context, episodeID int) ([]movielib.Release, error) {
	var raw []rawRelease
	if err := c.call(ctx, "GET", fmt.Sprintf("/release?episodeId=%d", episodeID), nil, &raw, true); err != nil {
		return nil, err
	}
	out := make([]movielib.Release, 0, len(raw))
	for _, r := range raw {
		if r.GUID == "" || r.FullSeason || (r.DownloadAllowed != nil && !*r.DownloadAllowed) {
			continue
		}
		other := false
		for _, why := range r.Rejections {
			w := strings.ToLower(why)
			if strings.Contains(w, "wrong episode") || strings.Contains(w, "wrong season") || strings.Contains(w, "unknown series") || strings.Contains(w, "season pack") {
				other = true
			}
		}
		if other {
			continue
		}
		rel := movielib.FromTitle(r.Title, r.Size)
		if rel.Disc {
			continue
		}
		rel.GUID, rel.IndexerID, rel.Indexer, rel.Protocol = r.GUID, r.IndexerID, r.Indexer, strings.ToLower(r.Protocol)
		rel.AgeDays = r.Age
		rel.Seeders = -1
		if r.Seeders != nil {
			rel.Seeders = *r.Seeders
		}
		out = append(out, rel)
	}
	movielib.Rank(out)
	return out, nil
}

// Grab marks the episode wanted (so showlib imports what lands), then sends that
// exact release to showlib's download client.
func (c *Client) Grab(ctx context.Context, episodeID int, guid string, indexerID int) error {
	if guid == "" || indexerID <= 0 {
		return &Error{400, "guid and indexerId are required"}
	}
	if err := c.setMonitored(ctx, episodeID, true); err != nil {
		return err
	}
	err := c.call(ctx, "POST", "/release", map[string]any{"guid": guid, "indexerId": indexerID}, nil, true)
	if err != nil {
		if se, ok := err.(*Error); ok && strings.Contains(se.Msg, "404") {
			return &Error{410, "That search expired. Open Download again to search anew."}
		}
		return err
	}
	return nil
}

func (c *Client) setMonitored(ctx context.Context, episodeID int, on bool) error {
	return c.call(ctx, "PUT", "/episode/monitor", map[string]any{"episodeIds": []int{episodeID}, "monitored": on}, nil, false)
}

// QueueItem is one download in showlib's queue, shaped like movielib's for the TV.
type QueueItem struct {
	ID        int     `json:"id"`
	EpisodeID int     `json:"episodeId"`
	SeriesID  int     `json:"seriesId"`
	Season    int     `json:"season"`
	Episode   int     `json:"episode"`
	Title     string  `json:"title"`
	Release   string  `json:"release"`
	Size      float64 `json:"size"`
	Left      float64 `json:"left"`
	Pct       int     `json:"pct"`
	TimeLeft  string  `json:"timeLeft"`
	State     string  `json:"state"` // downloading | queued | importing | warning | done
	Client    string  `json:"client"`
	Protocol  string  `json:"protocol"`
	Label     string  `json:"label"`
}

// Queue lists what showlib is downloading now, one item per episode.
func (c *Client) Queue(ctx context.Context) ([]QueueItem, error) {
	var q struct {
		Records []struct {
			ID                    int     `json:"id"`
			EpisodeID             int     `json:"episodeId"`
			SeriesID              int     `json:"seriesId"`
			Title                 string  `json:"title"`
			Size                  float64 `json:"size"`
			SizeLeft              float64 `json:"sizeleft"`
			TimeLeft              string  `json:"timeleft"`
			Status                string  `json:"status"`
			TrackedDownloadState  string  `json:"trackedDownloadState"`
			TrackedDownloadStatus string  `json:"trackedDownloadStatus"`
			DownloadClient        string  `json:"downloadClient"`
			Protocol              string  `json:"protocol"`
			Series                *struct {
				Title string `json:"title"`
			} `json:"series"`
			Episode *struct {
				Season int `json:"seasonNumber"`
				Number int `json:"episodeNumber"`
			} `json:"episode"`
		} `json:"records"`
	}
	if err := c.call(ctx, "GET", "/queue?pageSize=100&includeSeries=true&includeEpisode=true", nil, &q, false); err != nil {
		return nil, err
	}
	out := make([]QueueItem, 0, len(q.Records))
	for _, r := range q.Records {
		it := QueueItem{ID: r.ID, EpisodeID: r.EpisodeID, SeriesID: r.SeriesID, Release: r.Title, Size: r.Size, Left: r.SizeLeft,
			TimeLeft: r.TimeLeft, Client: r.DownloadClient, Protocol: strings.ToLower(r.Protocol), Label: movielib.Label(r.Title, int64(r.Size))}
		it.Title = r.Title
		if r.Series != nil && r.Series.Title != "" {
			it.Title = r.Series.Title
		}
		if r.Episode != nil {
			it.Season, it.Episode = r.Episode.Season, r.Episode.Number
		}
		if r.Size > 0 {
			it.Pct = int((r.Size - r.SizeLeft) / r.Size * 100)
		}
		st := strings.ToLower(r.TrackedDownloadState)
		switch {
		case st == "importpending" || st == "importing":
			it.State = "importing"
		case strings.EqualFold(r.Status, "warning") || st == "failedpending" || strings.EqualFold(r.TrackedDownloadStatus, "warning"):
			it.State = "warning"
		case strings.EqualFold(r.Status, "completed"):
			it.State = "importing"
		case strings.EqualFold(r.Status, "queued") || (r.Size > 0 && r.SizeLeft >= r.Size):
			it.State = "queued"
		default:
			it.State = "downloading"
		}
		out = append(out, it)
	}
	return out, nil
}

// Cancel takes the episode's downloads out of showlib's queue and its client,
// blocklisting the release, and unmonitors an episode with no file so showlib
// does not fetch it again by itself. Answers whether anything was queued.
func (c *Client) Cancel(ctx context.Context, episodeID int) (bool, error) {
	q, err := c.Queue(ctx)
	if err != nil {
		return false, err
	}
	// Unmonitor first: a blocklisted download counts as failed, and showlib
	// searches a monitored episode again at once (seen live 2026-12-08: a
	// cancelled grab was replaced by another release 7 s later).
	if e, err := c.Get(ctx, episodeID); err == nil && !e.HasFile && e.Monitored {
		_ = c.setMonitored(ctx, episodeID, false)
	}
	n := 0
	for _, it := range q {
		if it.EpisodeID != episodeID {
			continue
		}
		if err := c.call(ctx, "DELETE", fmt.Sprintf("/queue/%d?removeFromClient=true&blocklist=true&skipRedownload=true", it.ID), nil, nil, false); err != nil {
			return n > 0, err
		}
		n++
	}
	return n > 0, nil
}
