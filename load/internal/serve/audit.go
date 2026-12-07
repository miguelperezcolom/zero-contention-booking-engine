package serve

import (
	"encoding/json"
	"io"
	"net/http"
	"sync"
	"time"
)

// Audit writes one JSON object per line: who asked for what, and what the service did. It records
// refusals as well as tests, so abuse attempts leave a trace.
type Audit struct {
	mu sync.Mutex
	w  io.Writer
}

// NewAudit logs to w; a nil w discards.
func NewAudit(w io.Writer) *Audit {
	if w == nil {
		w = io.Discard
	}
	return &Audit{w: w}
}

// AuditEntry is one line of the audit log.
type AuditEntry struct {
	Time         time.Time `json:"time"`
	Event        string    `json:"event"` // challenge, refused, started, stopped, finished, failed
	Remote       string    `json:"remote,omitempty"`
	ForwardedFor string    `json:"forwarded_for,omitempty"` // as received; set by our ingress only if there is one
	Test         string    `json:"test,omitempty"`
	Target       string    `json:"target,omitempty"`
	Origin       string    `json:"origin,omitempty"`
	Proof        string    `json:"proof,omitempty"` // allow-list, http, dns
	Code         int       `json:"code,omitempty"`  // HTTP status answered, for refusals
	Reason       string    `json:"reason,omitempty"`
	Rates        []int     `json:"rates,omitempty"`
	StepS        int       `json:"step_s,omitempty"`
	Destination  *int      `json:"destination,omitempty"`
	MaxSustained *int      `json:"max_sustained_rate,omitempty"`
	DurationS    float64   `json:"duration_s,omitempty"`
}

// Log writes e (with the time set if zero). r, if given, fills the remote fields.
func (a *Audit) Log(r *http.Request, e AuditEntry) {
	if e.Time.IsZero() {
		e.Time = time.Now().UTC()
	}
	if r != nil {
		e.Remote = r.RemoteAddr
		e.ForwardedFor = r.Header.Get("X-Forwarded-For")
	}
	b, err := json.Marshal(e)
	if err != nil {
		return
	}
	a.mu.Lock()
	a.w.Write(append(b, '\n'))
	a.mu.Unlock()
}
