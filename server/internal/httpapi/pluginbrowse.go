package httpapi

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"time"

	"github.com/bchoor/marquee/server/internal/plugins"
)

// Admin routes for Settings, Plugins, Browse: the catalogs the page lists
// plugins from, plugins added by address, and each plugin's form and test
// (docs/plugins.md, "Browse and configure").

const maxCatalogs = 10

// catalogRefs is the stored catalog list, or the default one until the page
// changes it.
func (s *server) catalogRefs() []plugins.CatalogRef {
	var list []plugins.CatalogRef
	if raw := s.Settings.Getenv("PLUGIN_CATALOGS"); raw != "" && json.Unmarshal([]byte(raw), &list) == nil {
		return list
	}
	return []plugins.CatalogRef{{URL: plugins.DefaultCatalog}}
}

func (s *server) catalogsStored() bool { return s.Settings.Getenv("PLUGIN_CATALOGS") != "" }

type catalogView struct {
	URL      string `json:"url"`
	Host     string `json:"host"`
	HasToken bool   `json:"has_token"`
}

func (s *server) catalogsAnswer(w http.ResponseWriter) {
	out := []catalogView{}
	for _, c := range s.catalogRefs() {
		host := ""
		if u, err := url.Parse(c.URL); err == nil {
			host = u.Hostname()
		}
		out = append(out, catalogView{c.URL, host, c.Token != ""})
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"catalogs": out, "default": !s.catalogsStored(), "default_url": plugins.DefaultCatalog})
}

func (s *server) adminPluginCatalogs(w http.ResponseWriter, _ *http.Request) { s.catalogsAnswer(w) }

// adminPluginCatalogsSet: PUT {"catalogs":[{"url","token"}]} replaces the list.
// A token left out keeps the one stored for that URL, "" clears it. {"reset":true}
// goes back to the default catalog.
func (s *server) adminPluginCatalogsSet(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Reset    bool `json:"reset"`
		Catalogs []struct {
			URL   string  `json:"url"`
			Token *string `json:"token"`
		} `json:"catalogs"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&in) != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad request"})
		return
	}
	val := ""
	if !in.Reset {
		if len(in.Catalogs) > maxCatalogs {
			writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "at most 10 catalogs"})
			return
		}
		old := map[string]string{}
		for _, c := range s.catalogRefs() {
			old[c.URL] = c.Token
		}
		list := []plugins.CatalogRef{}
		seen := map[string]bool{}
		for _, c := range in.Catalogs {
			u, err := plugins.ValidCatalogURL(c.URL)
			if err != nil {
				writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
				return
			}
			if seen[u] {
				continue
			}
			seen[u] = true
			tok := old[u]
			if c.Token != nil {
				tok = *c.Token
			}
			list = append(list, plugins.CatalogRef{URL: u, Token: tok})
		}
		b, _ := json.Marshal(list)
		val = string(b)
	}
	if err := s.Settings.Set(map[string]string{"PLUGIN_CATALOGS": val}); err != nil {
		writeJSON(w, http.StatusInternalServerError, "no-store", map[string]string{"error": "cannot write the data folder"})
		return
	}
	s.catalogsAnswer(w)
}

func (s *server) adminPluginBrowse(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, "no-store", s.Plugins.Browse(ctx, s.catalogRefs()))
}

// adminPluginAddHTTP: POST {"url": "http://host:8100"} registers an HTTP plugin
// by its base address, with no restart.
func (s *server) adminPluginAddHTTP(w http.ResponseWriter, r *http.Request) {
	var in struct {
		URL string `json:"url"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<12)).Decode(&in) != nil || in.URL == "" {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "give the plugin's address"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	st, err := s.Plugins.AddHTTP(ctx, in.URL)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", st)
}

func (s *server) adminPluginTest(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	res, err := s.Plugins.Test(ctx, r.PathValue("id"))
	if err != nil {
		writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", res)
}

func (s *server) adminPluginSettings(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	f, err := s.Plugins.SettingsForm(ctx, r.PathValue("id"))
	if err != nil {
		writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"fields": f})
}

func (s *server) adminPluginSettingsSet(w http.ResponseWriter, r *http.Request) {
	var in map[string]any
	if json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&in) != nil || len(in) == 0 {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "nothing to save"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	if err := s.Plugins.PutSettings(ctx, r.PathValue("id"), in); err != nil {
		writeJSON(w, http.StatusBadGateway, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"saved": true})
}
