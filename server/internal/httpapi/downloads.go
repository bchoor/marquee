package httpapi

import "sync"

// hub carries extension download events to /events listeners (see extensiondl.go).
type hub struct {
	mu     sync.Mutex
	msgs   map[chan string]bool // named events with a body (extension downloads)
	pstart bool
}

var downloads = &hub{msgs: map[chan string]bool{}}
