package httpapi

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Sports replays streamed from feednet through streammount (Bikram, 2026-12-08). streammount's
// add-on lists streams only for IMDb ids, but its /stremio/<key>/play takes any dlfile link
// with any content id, so the streams are built here from sportlib's own releases.
// The play links carry streammount's key and the indexer's: they are never logged.

const streammountTTL = 10 * time.Minute

// streamsEntry is one event's streams; ready closes when the (slow) search is done.
type streamsEntry struct {
	ready   chan struct{}
	at      time.Time
	streams []map[string]any
	err     error
}

var streammountCache = struct {
	sync.Mutex
	m map[int]*streamsEntry
}{m: map[int]*streamsEntry{}}

func (s *server) streammountOn() bool {
	return s.Config.streammountURL != "" && s.Config.streammountKey != "" && s.sportlib.Up()
}

// sportlibStreams: GET /sportlib/streams?eventId=N, the event's feednet releases as add-on-shaped streams.
func (s *server) sportlibStreams(w http.ResponseWriter, r *http.Request) {
	if !s.sportlib.Up() {
		s.notConfigured(w, "sportlib")
		return
	}
	if !s.streammountOn() {
		s.notConfigured(w, "streammount")
		return
	}
	id, err := strconv.Atoi(r.URL.Query().Get("eventId"))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "eventId required"})
		return
	}
	c := &streammountCache
	c.Lock()
	e := c.m[id]
	if e != nil && e.err == nil && !e.at.IsZero() && time.Since(e.at) > streammountTTL {
		e = nil
	}
	if e == nil {
		for k, o := range c.m {
			if !o.at.IsZero() && time.Since(o.at) > streammountTTL {
				delete(c.m, k)
			}
		}
		e = &streamsEntry{ready: make(chan struct{})}
		c.m[id] = e
		go s.fillStreams(id, e)
	}
	c.Unlock()
	select {
	case <-e.ready:
	case <-r.Context().Done():
		return
	}
	if e.err != nil {
		c.Lock()
		if c.m[id] == e {
			delete(c.m, id) // a failure is not kept: the next ask searches again
		}
		c.Unlock()
		s.sportlibErr(w, e.err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"streams": e.streams})
}

// fillStreams runs the search on its own context (the first asker may leave; the next one still wants it).
func (s *server) fillStreams(id int, e *streamsEntry) {
	defer close(e.ready)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	rels, err := s.sportlib.Releases(ctx, id)
	if err != nil {
		e.err = err
		return
	}
	out := []map[string]any{} // Releases is ranked best first; the order stays
	for _, rel := range rels {
		if rel.Protocol != "feednet" {
			continue
		}
		dl := s.sportlib.DownloadURL(id, rel.GUID)
		if dl == "" {
			continue
		}
		size := rel.SizeLabel
		line := ""
		if size != "" {
			line += "💾 " + size + " "
		}
		if rel.Indexer != "" {
			line += "🌐 " + rel.Indexer
		}
		out = append(out, map[string]any{
			"name":  "streammount\nfeednet",
			"title": strings.TrimSpace(rel.Title + "\n" + line),
			"url":   s.streammountPlayURL(id, rel.GUID, rel.Title, rel.Indexer, dl),
			"behaviorHints": map[string]any{
				"filename":  rel.Title,
				"videoSize": rel.Size,
			},
		})
	}
	e.streams, e.at = out, time.Now()
	s.Log.Info("sportlib streams", "eventId", id, "feednet", len(out), "of", len(rels), "host", hostOf(s.Config.streammountURL))
}

// streammountPlayURL: streammount's play endpoint for one dlfile. The release token is stable per
// release so streammount's memory of failed releases holds across searches.
func (s *server) streammountPlayURL(eventID int, guid, title, indexer, dlfile string) string {
	sum := sha256.Sum256([]byte(guid))
	q := url.Values{}
	q.Set("release", "mq-"+hex.EncodeToString(sum[:])[:16])
	q.Set("id", fmt.Sprintf("sportlib:%d", eventID))
	q.Set("type", "movie")
	q.Set("url", s.dlfileHostName(dlfile))
	q.Set("title", title)
	q.Set("indexer", indexer)
	return s.Config.streammountURL + "/stremio/" + url.PathEscape(s.Config.streammountKey) + "/play?" + q.Encode()
}

// dlfileHostName swaps a literal private IP host for streammount_dlfile_HOST, keeping the port.
func (s *server) dlfileHostName(raw string) string {
	name := s.Config.streammountNZBHost
	if name == "" {
		return raw
	}
	u, err := url.Parse(raw)
	if err != nil {
		return raw
	}
	ip := net.ParseIP(u.Hostname())
	if ip == nil || !(ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast()) {
		return raw
	}
	if p := u.Port(); p != "" {
		u.Host = net.JoinHostPort(name, p)
	} else {
		u.Host = name
	}
	return u.String()
}

func hostOf(raw string) string {
	u, err := url.Parse(raw)
	if err != nil {
		return ""
	}
	return u.Host
}
