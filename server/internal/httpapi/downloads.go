package httpapi

import "sync"

// hub carries plugin download events to /events listeners (see plugindl.go).
type hub struct {
	mu     sync.Mutex
	msgs   map[chan string]bool // named events with a body (plugin downloads)
	pstart bool
}

var downloads = &hub{msgs: map[chan string]bool{}}
