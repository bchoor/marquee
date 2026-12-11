package httpapi

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/bchoor/marquee/server/internal/usage"
)

// Pairing: a TV that has no token asks for a short code (POST /pair/start), shows
// it, and polls (GET /pair/poll?id=...) with its own secret id. Someone with the
// server token approves the code on the admin page or with POST /admin/pair/{code}/approve;
// the next poll hands the TV the token, once. Only start and poll are open. The code
// alone never returns a token: the poll needs the id only the TV was given.

const (
	pairTTL     = 10 * time.Minute
	pairMax     = 10
	pairPerAddr = 5 // starts per address per pairTTL
	pairAlpha   = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
)

type pairEntry struct {
	code, name, addr string
	made             time.Time
	state            string // "pending", "approved", "denied"
}

type pairBook struct {
	mu   sync.Mutex
	byID map[string]*pairEntry
}

func newPairBook() *pairBook { return &pairBook{byID: map[string]*pairEntry{}} }

// sweep drops expired entries; the caller holds the lock.
func (b *pairBook) sweep() {
	for id, e := range b.byID {
		if time.Since(e.made) > pairTTL {
			delete(b.byID, id)
		}
	}
}

func randCode() string {
	buf := make([]byte, 6)
	_, _ = rand.Read(buf)
	out := make([]byte, 6)
	for i, c := range buf {
		out[i] = pairAlpha[int(c)%len(pairAlpha)]
	}
	return string(out)
}

func (s *server) pairStart(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name string `json:"name"`
	}
	_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<10)).Decode(&in)
	name := strings.TrimSpace(in.Name)
	if len(name) > 40 {
		name = name[:40]
	}
	addr := usage.Address(r)
	b := s.pairs
	b.mu.Lock()
	defer b.mu.Unlock()
	b.sweep()
	n, pending := 0, 0
	for _, e := range b.byID {
		if e.addr == addr {
			n++
		}
		if e.state == "pending" {
			pending++
		}
	}
	if n >= pairPerAddr || pending >= pairMax {
		writeJSON(w, http.StatusTooManyRequests, "no-store", map[string]string{"error": "too many pairing requests"})
		return
	}
	code := randCode()
	for {
		taken := false
		for _, e := range b.byID {
			taken = taken || e.code == code
		}
		if !taken {
			break
		}
		code = randCode()
	}
	idb := make([]byte, 16)
	_, _ = rand.Read(idb)
	id := hex.EncodeToString(idb)
	b.byID[id] = &pairEntry{code: code, name: name, addr: addr, made: time.Now(), state: "pending"}
	s.Log.Info("pairing requested", "tv", name)
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"id": id, "code": code, "expiresInS": int(pairTTL.Seconds())})
}

func (s *server) pairPoll(w http.ResponseWriter, r *http.Request) {
	id := r.URL.Query().Get("id")
	b := s.pairs
	b.mu.Lock()
	defer b.mu.Unlock()
	b.sweep()
	e := b.byID[id]
	if e == nil {
		writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": "unknown or expired"})
		return
	}
	switch e.state {
	case "approved":
		delete(b.byID, id) // the token goes out once
		writeJSON(w, http.StatusOK, "no-store", map[string]string{"status": "approved", "token": s.Config.Token})
	case "denied":
		delete(b.byID, id)
		writeJSON(w, http.StatusOK, "no-store", map[string]string{"status": "denied"})
	default:
		writeJSON(w, http.StatusOK, "no-store", map[string]string{"status": "pending"})
	}
}

func (s *server) adminPairList(w http.ResponseWriter, _ *http.Request) {
	b := s.pairs
	b.mu.Lock()
	defer b.mu.Unlock()
	b.sweep()
	list := []map[string]any{}
	for _, e := range b.byID {
		if e.state == "pending" {
			list = append(list, map[string]any{"code": e.code, "name": e.name, "address": e.addr, "ageS": int(time.Since(e.made).Seconds())})
		}
	}
	sort.Slice(list, func(i, j int) bool { return list[i]["ageS"].(int) < list[j]["ageS"].(int) })
	writeJSON(w, http.StatusOK, "no-store", map[string]any{"pending": list})
}

func (s *server) pairSet(w http.ResponseWriter, r *http.Request, state string) {
	code := strings.ToUpper(r.PathValue("code"))
	b := s.pairs
	b.mu.Lock()
	defer b.mu.Unlock()
	b.sweep()
	for _, e := range b.byID {
		if e.code == code && e.state == "pending" {
			e.state = state
			s.Log.Info("pairing "+state, "tv", e.name)
			w.WriteHeader(http.StatusNoContent)
			return
		}
	}
	writeJSON(w, http.StatusNotFound, "no-store", map[string]string{"error": "no pending code"})
}

func (s *server) adminPairApprove(w http.ResponseWriter, r *http.Request) {
	s.pairSet(w, r, "approved")
}
func (s *server) adminPairDeny(w http.ResponseWriter, r *http.Request) { s.pairSet(w, r, "denied") }
