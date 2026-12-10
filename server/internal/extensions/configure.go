package extensions

// What the admin page's Configure and Test need from an extension that is already
// set up: its settings form (GET/PUT /settings) and a live check of its routes.
// Nothing here logs a path or a query; answers shown on the page have every URL
// cut to its host.

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// SettingField is one field of an extension's own settings form. A secret's value
// is never passed on: Set says whether it holds one.
type SettingField struct {
	ID    string `json:"id"`
	Label string `json:"label,omitempty"`
	Type  string `json:"type"` // text | secret | bool | list
	Value any    `json:"value,omitempty"`
	Set   bool   `json:"set"`
}

// TestStep is one call of a Test.
type TestStep struct {
	Name   string `json:"name"`
	OK     bool   `json:"ok"`
	Detail string `json:"detail"`
}

// TestResult is what the Test button shows.
type TestResult struct {
	OK    bool       `json:"ok"`
	Steps []TestStep `json:"steps"`
	At    time.Time  `json:"at"`
}

// scrubURLs cuts every URL in text to its host (extension errors can echo links
// that carry keys) and shortens it for the page.
func scrubURLs(s string) string {
	s = redact(s)
	if len(s) > 200 {
		s = s[:200] + "…"
	}
	return s
}

// pcall makes one request to an extension the way the host does (token, transport)
// and reads up to 4 MB. The error never holds the URL.
func (h *Host) pcall(ctx context.Context, p *extension, method, path string, body []byte) (int, []byte, error) {
	var rd io.Reader
	if body != nil {
		rd = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, method, p.base.String()+path, rd)
	if err != nil {
		return 0, nil, errors.New("bad request")
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	req.Header.Set("Accept", "application/json")
	h.sign(req, p.id)
	resp, err := h.clientFor(p, 15*time.Second).Do(req)
	if err != nil {
		return 0, nil, errors.New("unreachable")
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	return resp.StatusCode, b, nil
}

// answerError turns a non-2xx answer into short text for the page.
func answerError(code int, b []byte) string {
	var e struct {
		Error string `json:"error"`
	}
	if json.Unmarshal(b, &e) == nil && e.Error != "" {
		return fmt.Sprintf("answered %d: %s", code, scrubURLs(e.Error))
	}
	return fmt.Sprintf("answered %d", code)
}

// Test reads the extension's manifest and, when it lists download, its queue.
func (h *Host) Test(ctx context.Context, id string) (*TestResult, error) {
	p := h.get(id)
	if p == nil {
		return nil, errors.New("no extension " + safe(id))
	}
	res := &TestResult{OK: true, At: time.Now().UTC()}
	step := func(name string, ok bool, detail string) {
		res.Steps = append(res.Steps, TestStep{name, ok, detail})
		res.OK = res.OK && ok
	}
	if p.isDisabled() {
		step("manifest", false, "the extension is turned off")
		return res, nil
	}
	code, b, err := h.pcall(ctx, p, http.MethodGet, "/manifest", nil)
	var m Manifest
	switch {
	case err != nil:
		step("manifest", false, err.Error())
	case code != http.StatusOK:
		step("manifest", false, answerError(code, b))
	case json.Unmarshal(b, &m) != nil:
		step("manifest", false, "not valid JSON")
	case m.ID != id:
		step("manifest", false, fmt.Sprintf("manifest id %q does not match %q", safe(m.ID), id))
	case m.API != API:
		step("manifest", false, fmt.Sprintf("extension speaks api %d, host speaks %d", m.API, API))
	default:
		step("manifest", true, strings.TrimSpace(scrubURLs(m.Name)+" "+scrubURLs(m.Version)))
	}
	if res.OK && hasCap(&m, "download") {
		code, b, err := h.pcall(ctx, p, http.MethodGet, "/download/queue", nil)
		var q struct {
			Queue []json.RawMessage `json:"queue"`
		}
		switch {
		case err != nil:
			step("download queue", false, err.Error())
		case code != http.StatusOK:
			step("download queue", false, answerError(code, b))
		case json.Unmarshal(b, &q) != nil:
			step("download queue", false, "not valid JSON")
		default:
			step("download queue", true, fmt.Sprintf("%d in the queue", len(q.Queue)))
		}
	}
	h.check(ctx, p) // the extension list shows what this test saw
	return res, nil
}

func (h *Host) settingsExtension(id string) (*extension, error) {
	p := h.get(id)
	if p == nil || p.isDisabled() {
		return nil, errors.New("no extension " + safe(id))
	}
	p.mu.Lock()
	m := p.st.Manifest
	p.mu.Unlock()
	if m == nil || !hasCap(m, "settings") {
		return nil, errors.New("the extension has no settings of its own")
	}
	return p, nil
}

// SettingsForm reads the extension's GET /settings, secrets without their values.
func (h *Host) SettingsForm(ctx context.Context, id string) ([]SettingField, error) {
	p, err := h.settingsExtension(id)
	if err != nil {
		return nil, err
	}
	code, b, err := h.pcall(ctx, p, http.MethodGet, "/settings", nil)
	if err != nil {
		return nil, err
	}
	if code != http.StatusOK {
		return nil, errors.New(answerError(code, b))
	}
	var in struct {
		Fields []SettingField `json:"fields"`
	}
	if json.Unmarshal(b, &in) != nil {
		return nil, errors.New("the extension's settings are not valid JSON")
	}
	for i := range in.Fields {
		f := &in.Fields[i]
		switch v := f.Value.(type) {
		case nil:
		case string:
			f.Set = v != ""
		default:
			f.Set = true
		}
		if f.Type == "secret" {
			f.Value = nil
		}
	}
	if in.Fields == nil {
		in.Fields = []SettingField{}
	}
	return in.Fields, nil
}

// PutSettings passes {"<id>": value} on to the extension's PUT /settings.
func (h *Host) PutSettings(ctx context.Context, id string, vals map[string]any) error {
	p, err := h.settingsExtension(id)
	if err != nil {
		return err
	}
	b, _ := json.Marshal(vals)
	code, rb, err := h.pcall(ctx, p, http.MethodPut, "/settings", b)
	if err != nil {
		return err
	}
	if code != http.StatusOK {
		return errors.New(answerError(code, rb))
	}
	return nil
}
