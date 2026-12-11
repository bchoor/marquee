package extensions

// Views: what the admin page shows of an extension per profile, read only
// from what the host already keeps (cache.go). An extension names them in
// its manifest:
//
//	"views":[{"id":"continue_watching","title":"Continue watching","row":"continue_watching"},
//	         {"id":"progress","title":"Progress","history":true}]
//
// A row view is the profile's kept answer of GET catalog/rows/{row}; a history
// view is the profile's history. Showing one never calls the extension.

import (
	"encoding/json"
	"net/url"
	"sort"
	"time"
)

// ViewDecl is one view an extension names in its manifest.
type ViewDecl struct {
	ID      string `json:"id"`
	Title   string `json:"title"`
	Row     string `json:"row,omitempty"`
	History bool   `json:"history,omitempty"`
}

// ViewList is one extension's views and the profiles that have something kept.
type ViewList struct {
	Extension string     `json:"extension"`
	Name      string     `json:"name"`
	Views     []ViewDecl `json:"views"`
	Profiles  []string   `json:"profiles"`
}

// ViewRow is one line of a view's table.
type ViewRow struct {
	ID       string    `json:"id"`
	Title    string    `json:"title"`
	Type     string    `json:"type,omitempty"`
	Show     string    `json:"show,omitempty"`
	Season   int       `json:"season,omitempty"`
	Episode  int       `json:"episode,omitempty"`
	Poster   string    `json:"poster,omitempty"`
	Progress int       `json:"progress,omitempty"` // 0-100, from the source
	ResumeMs int64     `json:"resume_ms,omitempty"`
	LengthMs int64     `json:"length_ms,omitempty"`
	Watched  bool      `json:"watched,omitempty"`
	Updated  time.Time `json:"updated,omitzero"`
}

// ViewPage is GET /admin/extensions/{id}/views/{view}?profile=.
type ViewPage struct {
	View    ViewDecl  `json:"view"`
	Profile string    `json:"profile"`
	KeptAt  time.Time `json:"kept_at,omitzero"`
	Old     bool      `json:"old,omitempty"`
	Items   []ViewRow `json:"items"`
}

func (h *Host) manifestOf(p *extension) *Manifest {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.st.Manifest
}

// Views lists every extension that names views.
func (h *Host) Views() []ViewList {
	out := []ViewList{}
	for _, st := range h.List() {
		if st.Manifest == nil || len(st.Manifest.Views) == 0 {
			continue
		}
		p := h.get(st.ID)
		if p == nil {
			continue
		}
		seen := map[string]bool{}
		c := h.cacheOf(p)
		c.loadAll()
		c.mu.Lock()
		for _, e := range c.entries {
			seen[e.Profile] = true
		}
		c.mu.Unlock()
		hs := h.historyOf(p.id)
		hs.mu.Lock()
		for prof := range hs.m {
			seen[prof] = true
		}
		hs.mu.Unlock()
		profs := []string{}
		for k := range seen {
			if k != "" {
				profs = append(profs, k)
			}
		}
		sort.Strings(profs)
		out = append(out, ViewList{Extension: st.ID, Name: st.Manifest.Name, Views: st.Manifest.Views, Profiles: profs})
	}
	return out
}

// View is one view's table for one profile; nil when there is no such view.
func (h *Host) View(id, view, profile string) *ViewPage {
	p := h.get(id)
	if p == nil {
		return nil
	}
	m := h.manifestOf(p)
	if m == nil {
		return nil
	}
	var decl *ViewDecl
	for i := range m.Views {
		if m.Views[i].ID == view {
			decl = &m.Views[i]
		}
	}
	if decl == nil {
		return nil
	}
	out := &ViewPage{View: *decl, Profile: profile, Items: []ViewRow{}}
	c := h.cacheOf(p)
	c.loadAll()
	names := h.keptNames(c, profile)
	if decl.History {
		for _, e := range h.historyOf(id).list(profile) {
			out.Items = append(out.Items, ViewRow{ID: e.Series, Show: first(names[e.Series], e.Series), Season: e.Season, Episode: e.Episode,
				ResumeMs: e.Ms, LengthMs: e.DurationMs, Watched: e.Finished, Updated: e.At})
		}
		return out
	}
	want := "/catalog/rows/" + url.PathEscape(decl.Row)
	var best *cacheEntry
	c.mu.Lock()
	for _, e := range c.entries {
		if e.Profile == profile && e.Path == want && (best == nil || e.At.After(best.At)) {
			best = e
		}
	}
	var body []byte
	if best != nil {
		out.KeptAt, out.Old, body = best.At, best.old(), best.Body
	}
	c.mu.Unlock()
	var r struct {
		Items []item `json:"items"`
	}
	_ = json.Unmarshal(body, &r)
	for _, it := range r.Items {
		vr := ViewRow{ID: it.ID, Title: it.Title, Type: it.Type, Poster: first(it.Poster, it.Still), Progress: it.Progress}
		if it.Type == "episode" {
			vr.ID, vr.Show, vr.Season, vr.Episode = it.SeriesID, it.SeriesTitle, it.Season, it.Episode
		}
		out.Items = append(out.Items, vr)
	}
	return out
}

// keptNames maps the ids in a profile's kept rows to their titles, so a
// history line can show a name instead of an id.
func (h *Host) keptNames(c *answerCache, profile string) map[string]string {
	names := map[string]string{}
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, e := range c.entries {
		if e.Profile != profile {
			continue
		}
		var r struct {
			Items []item `json:"items"`
		}
		if json.Unmarshal(e.Body, &r) != nil {
			continue
		}
		for _, it := range r.Items {
			if it.Type == "episode" && it.SeriesID != "" && it.SeriesTitle != "" {
				names[it.SeriesID] = it.SeriesTitle
			} else if it.ID != "" && it.Title != "" {
				names[it.ID] = it.Title
			}
		}
	}
	return names
}
