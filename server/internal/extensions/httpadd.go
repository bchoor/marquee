package extensions

// HTTP extensions added at run time: the admin page gives an extension's base URL, the
// host reads its manifest, registers it with no restart and keeps the list (in
// the settings file, through Options.SaveAdded). They sit beside the ones in
// MARQUEE_EXTENSIONS, which the page cannot remove.

import (
	"context"
	"errors"
	"fmt"
	"net/url"
	"strings"
)

// parseBase checks the address of an HTTP extension and drops a trailing slash.
func parseBase(raw string) (*url.URL, error) {
	raw = strings.TrimRight(strings.TrimSpace(raw), "/")
	u, err := url.Parse(raw)
	switch {
	case err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "":
		return nil, errors.New("the address must start with http:// or https://")
	case u.User != nil || u.RawQuery != "" || u.Fragment != "":
		return nil, errors.New("give the extension's base address only: no login, query or #")
	case strings.HasSuffix(u.Path, ".wasm"):
		return nil, errors.New("that is a .wasm file: install it from a URL instead")
	}
	return u, nil
}

// AddHTTP registers the HTTP extension whose base URL is raw. Its id is the one in
// its manifest, which must be answering now.
func (h *Host) AddHTTP(ctx context.Context, raw string) (*Status, error) {
	if h == nil {
		return nil, errors.New("extensions are not available")
	}
	base, err := parseBase(raw)
	if err != nil {
		return nil, err
	}
	h.installMu.Lock()
	defer h.installMu.Unlock()
	m, err := h.manifestFrom(ctx, h.client, base, "")
	if err != nil {
		return nil, fmt.Errorf("no extension answers at %s: %w", base.Host, err)
	}
	switch {
	case !idRE.MatchString(m.ID):
		return nil, errors.New("the extension's id must be lower-case letters, digits and dashes")
	case m.API != API:
		return nil, fmt.Errorf("extension speaks api %d, host speaks %d", m.API, API)
	case h.get(m.ID) != nil || h.reg.get(m.ID) != nil:
		return nil, fmt.Errorf("an extension with id %q is already set up", m.ID)
	}
	p := &extension{id: m.ID, kind: kindHTTP, origin: originAdded, base: base, st: Status{ID: m.ID, Kind: kindHTTP, Origin: originAdded, Host: base.Host}}
	p.proxy = h.newProxy(p)
	h.mu.Lock()
	h.extensions[m.ID] = p
	h.added[m.ID] = base.String()
	err = h.persistAddedLocked()
	if err != nil {
		delete(h.extensions, m.ID)
		delete(h.added, m.ID)
	}
	h.mu.Unlock()
	if err != nil {
		return nil, errors.New("cannot write the data folder")
	}
	h.check(h.ctx, p)
	h.log.Info("http extension added", "id", m.ID, "host", base.Host)
	p.mu.Lock()
	st := p.st
	p.mu.Unlock()
	return &st, nil
}

// RemoveHTTP forgets an HTTP extension added by address. One set in
// MARQUEE_EXTENSIONS has to be removed there.
func (h *Host) RemoveHTTP(id string) error {
	h.installMu.Lock()
	defer h.installMu.Unlock()
	h.mu.Lock()
	defer h.mu.Unlock()
	p := h.extensions[id]
	switch {
	case p == nil || p.kind != kindHTTP:
		return errors.New("no HTTP extension " + safe(id))
	case p.origin != originAdded:
		return errors.New("this extension is set in MARQUEE_EXTENSIONS: remove it there")
	}
	addr := h.added[id]
	delete(h.extensions, id)
	delete(h.added, id)
	if err := h.persistAddedLocked(); err != nil {
		h.extensions[id], h.added[id] = p, addr
		return errors.New("cannot write the data folder")
	}
	h.log.Info("http extension removed", "id", id, "host", p.base.Host)
	return nil
}

func (h *Host) persistAddedLocked() error {
	if h.saveAdded == nil {
		return nil
	}
	m := make(map[string]string, len(h.added))
	for k, v := range h.added {
		m[k] = v
	}
	return h.saveAdded(m)
}

// IsHTTP says whether id is an HTTP extension.
func (h *Host) IsHTTP(id string) bool {
	p := h.get(id)
	return p != nil && p.kind == kindHTTP
}
