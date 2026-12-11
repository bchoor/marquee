package httpapi

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"

	"github.com/bchoor/marquee/server/internal/extensions"
)

// Extension host routes (internal/extensions, docs/extensions.md).

// extensionList is GET /extensions: every configured extension and whether it is up.
// With no extensions configured it answers an empty list.
func (s *server) extensionList(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"api": 1, "extensions": s.Extensions.List()})
}

// extensionCall passes /extensions/{id}/{op}/{rest...} through to the extension, or
// answers /extensions/{id}/stremio/... as a Stremio add-on built from it.
func (s *server) extensionCall(w http.ResponseWriter, r *http.Request) {
	if s.Extensions == nil {
		s.notConfigured(w, "extensions")
		return
	}
	if r.PathValue("op") == "stremio" {
		s.Extensions.Stremio(w, r, r.PathValue("id"), r.PathValue("rest"))
		return
	}
	s.Extensions.Serve(w, r, r.PathValue("id"), r.PathValue("op"), r.PathValue("rest"))
}

// Admin routes for wasm extensions (docs/extensions.md, "Installing"): check a
// source and see what it asks for, install it, update, roll back, turn off,
// remove, and set its secrets. All behind SERVER_TOKEN like the rest of /admin.

func (s *server) adminExtensions(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"installed": s.Extensions.Entries(), "extensions": s.Extensions.List()})
}

// adminExtensionViews lists every extension's views and profiles (views.go in
// the extensions package); adminExtensionView is one view for one profile.
func (s *server) adminExtensionViews(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"extensions": s.Extensions.Views()})
}

func (s *server) adminExtensionView(w http.ResponseWriter, r *http.Request) {
	v := s.Extensions.View(r.PathValue("id"), r.PathValue("view"), r.URL.Query().Get("profile"))
	if v == nil {
		writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": "no such view"})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", v)
}

// adminExtensionCheck takes {"source": "https://...wasm" | "file:///...wasm"},
// or an uploaded file as the raw body (Content-Type application/wasm or
// application/octet-stream).
func (s *server) adminExtensionCheck(w http.ResponseWriter, r *http.Request) {
	var (
		c   *extensions.Check
		err error
	)
	if ct := r.Header.Get("Content-Type"); strings.HasPrefix(ct, "application/wasm") || strings.HasPrefix(ct, "application/octet-stream") {
		b, rerr := io.ReadAll(http.MaxBytesReader(w, r.Body, 64<<20))
		if rerr != nil {
			writeJSON(w, http.StatusRequestEntityTooLarge, "no-store", map[string]string{"error": "file over 64 MB"})
			return
		}
		c, err = s.Extensions.CheckBytes(r.Context(), b, "upload")
	} else {
		var in struct {
			Source string `json:"source"`
		}
		if json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&in) != nil || in.Source == "" {
			writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "give a source URL or file path, or upload a file"})
			return
		}
		c, err = s.Extensions.CheckSource(r.Context(), strings.TrimSpace(in.Source))
	}
	if err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", c)
}

func (s *server) adminExtensionUpdateCheck(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var src string
	for _, e := range s.Extensions.Entries() {
		if e.ID == id {
			src = e.Source
		}
	}
	if src == "" || src == "upload" {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "this extension was uploaded: upload the new file instead"})
		return
	}
	c, err := s.Extensions.CheckSource(r.Context(), src)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", c)
}

func (s *server) adminExtensionInstall(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Staged     string `json:"staged"`
		Source     string `json:"source"`
		ConfirmNew bool   `json:"confirm_new"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&in) != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad request"})
		return
	}
	e, err := s.Extensions.Install(r.Context(), in.Staged, in.Source, in.ConfirmNew)
	switch {
	case errors.Is(err, extensions.ErrConfirm):
		writeJSON(w, http.StatusConflict, "no-store", map[string]string{"error": err.Error()})
	case err != nil:
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
	default:
		writeJSON(w, http.StatusOK, "no-store", e)
	}
}

func (s *server) adminExtensionRollback(w http.ResponseWriter, r *http.Request) {
	e, err := s.Extensions.Rollback(r.Context(), r.PathValue("id"))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", e)
}

func (s *server) adminExtensionEnabled(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Enabled bool `json:"enabled"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<10)).Decode(&in) != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad request"})
		return
	}
	if err := s.Extensions.SetEnabled(r.PathValue("id"), in.Enabled); err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"enabled": in.Enabled})
}

func (s *server) adminExtensionRemove(w http.ResponseWriter, r *http.Request) {
	if s.Extensions.IsHTTP(r.PathValue("id")) {
		if err := s.Extensions.RemoveHTTP(r.PathValue("id")); err != nil {
			writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, "no-store", map[string]bool{"removed": true})
		return
	}
	if err := s.Extensions.Remove(r.PathValue("id"), r.URL.Query().Get("data") == "drop"); err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"removed": true})
}

func (s *server) adminExtensionSecrets(w http.ResponseWriter, r *http.Request) {
	st, err := s.Extensions.SecretState(r.PathValue("id"))
	if err != nil {
		writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"secrets": st})
}

func (s *server) adminExtensionSecretSet(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Value string `json:"value"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&in) != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": "bad request"})
		return
	}
	if err := s.Extensions.SetSecret(r.PathValue("id"), r.PathValue("name"), in.Value); err != nil {
		writeJSON(w, http.StatusBadRequest, "no-store", map[string]string{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, "no-store", map[string]bool{"saved": true})
}
