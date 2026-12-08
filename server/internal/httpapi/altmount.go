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

// Sports replays streamed from usenet through AltMount (Bikram, 2026-12-08). AltMount's
// add-on lists streams only for IMDb ids, but its /stremio/<key>/play takes any NZB link
// with any content id, so the streams are built here from Sportarr's own releases.
// The play links carry AltMount's key and the indexer's: they are never logged.

const altmountTTL = 10 * time.Minute

// streamsEntry is one event's streams; ready closes when the (slow) search is done.
type streamsEntry struct {
	ready   chan struct{}
	at      time.Time
	streams []map[string]any
	err     error
}

var altmountCache = struct {
	sync.Mutex
	m map[int]*streamsEntry
}{m: map[int]*streamsEntry{}}

func (s *server) altmountOn() bool {
	return s.Config.AltMountURL != "" && s.Config.AltMountKey != "" && s.Sportarr.Up()
}

// sportarrStreams: GET /sportarr/streams?eventId=N, the event's usenet releases as add-on-shaped streams.
func (s *server) sportarrStreams(w http.ResponseWriter, r *http.Request) {
	if !s.Sportarr.Up() {
		s.notConfigured(w, "sportarr")
		return
	}
	if !s.altmountOn() {
		s.notConfigured(w, "altmount")
		return
	}
	id, err := strconv.Atoi(r.URL.Query().Get("eventId"))
	if err != nil || id <= 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "eventId required"})
		return
	}
	c := &altmountCache
	c.Lock()
	e := c.m[id]
	if e != nil && e.err == nil && !e.at.IsZero() && time.Since(e.at) > altmountTTL {
		e = nil
	}
	if e == nil {
		for k, o := range c.m {
			if !o.at.IsZero() && time.Since(o.at) > altmountTTL {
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
		s.sportarrErr(w, e.err)
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"streams": e.streams})
}

// fillStreams runs the search on its own context (the first asker may leave; the next one still wants it).
func (s *server) fillStreams(id int, e *streamsEntry) {
	defer close(e.ready)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	rels, err := s.Sportarr.Releases(ctx, id)
	if err != nil {
		e.err = err
		return
	}
	out := []map[string]any{} // Releases is ranked best first; the order stays
	for _, rel := range rels {
		if rel.Protocol != "usenet" {
			continue
		}
		dl := s.Sportarr.DownloadURL(id, rel.GUID)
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
			"name":  "AltMount\nUsenet",
			"title": strings.TrimSpace(rel.Title + "\n" + line),
			"url":   s.altmountPlayURL(id, rel.GUID, rel.Title, rel.Indexer, dl),
			"behaviorHints": map[string]any{
				"filename":  rel.Title,
				"videoSize": rel.Size,
			},
		})
	}
	e.streams, e.at = out, time.Now()
	s.Log.Info("sportarr streams", "eventId", id, "usenet", len(out), "of", len(rels), "host", hostOf(s.Config.AltMountURL))
}

// altmountPlayURL: AltMount's play endpoint for one NZB. The release token is stable per
// release so AltMount's memory of failed releases holds across searches.
func (s *server) altmountPlayURL(eventID int, guid, title, indexer, nzb string) string {
	sum := sha256.Sum256([]byte(guid))
	q := url.Values{}
	q.Set("release", "mq-"+hex.EncodeToString(sum[:])[:16])
	q.Set("id", fmt.Sprintf("sportarr:%d", eventID))
	q.Set("type", "movie")
	q.Set("url", s.nzbHostName(nzb))
	q.Set("title", title)
	q.Set("indexer", indexer)
	return s.Config.AltMountURL + "/stremio/" + url.PathEscape(s.Config.AltMountKey) + "/play?" + q.Encode()
}

// nzbHostName swaps a literal private IP host for ALTMOUNT_NZB_HOST, keeping the port.
func (s *server) nzbHostName(raw string) string {
	name := s.Config.AltMountNZBHost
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
