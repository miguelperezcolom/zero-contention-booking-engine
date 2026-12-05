// Package serve is the hosted mode: it accepts tests over HTTP and streams their progress as
// Server-Sent Events. This iteration only loads targets of an allow-list (our own nodes) and has no
// authentication, so it must only be reachable inside the cluster.
package serve

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"zcbe-load/internal/mix"
	"zcbe-load/internal/runner"
)

// Config of the hosted service.
type Config struct {
	Allow         []string      // targets that may be loaded (base URLs)
	MaxRate       int           // highest rate a test may offer
	MaxDuration   time.Duration // longest ladder (steps × step duration)
	MaxStep       time.Duration // longest step
	MaxConcurrent int           // tests running at the same time
	Timeout       time.Duration // per request
	MaxInFlight   int
	Label         string // where the service runs, e.g. "Hetzner fsn1 (Cloudfleet)"
	Keep          int    // finished tests kept in memory
}

var errNotAllowed = errors.New("target is not in the allow-list")

// Server holds the tests (in memory: a restart forgets them).
type Server struct {
	cfg     Config
	allow   map[string]bool
	ctx     context.Context
	mu      sync.Mutex
	tests   map[string]*test
	order   []string
	running int
}

// New validates the allow-list. ctx cancels every running test.
func New(ctx context.Context, cfg Config) (*Server, error) {
	if len(cfg.Allow) == 0 {
		return nil, errors.New("serve needs at least one --allow-target")
	}
	if cfg.MaxConcurrent <= 0 {
		cfg.MaxConcurrent = 1
	}
	if cfg.Keep <= 0 {
		cfg.Keep = 100
	}
	s := &Server{cfg: cfg, allow: map[string]bool{}, ctx: ctx, tests: map[string]*test{}}
	for _, a := range cfg.Allow {
		n, err := NormalizeTarget(a)
		if err != nil {
			return nil, fmt.Errorf("allow-target %q: %w", a, err)
		}
		s.allow[n] = true
	}
	return s, nil
}

// NormalizeTarget reduces a base URL to scheme://host[:port][/path] without a trailing slash, query
// or fragment, so that allow-list checks compare like with like.
func NormalizeTarget(raw string) (string, error) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil {
		return "", err
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return "", errors.New("scheme must be http or https")
	}
	if u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
		return "", errors.New("expected a base URL like http://host:port")
	}
	return strings.ToLower(u.Scheme) + "://" + strings.ToLower(u.Host) + strings.TrimRight(u.Path, "/"), nil
}

// Handler routes POST /tests, GET /tests/{id}, GET /tests/{id}/events and GET /healthz.
func (s *Server) Handler() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /tests", s.create)
	m.HandleFunc("GET /tests/{id}", s.get)
	m.HandleFunc("GET /tests/{id}/events", s.events)
	m.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok\n")) })
	return m
}

// TestRequest is the body of POST /tests.
type TestRequest struct {
	Target      string `json:"target"`
	Rates       []int  `json:"rates"`
	StepS       int    `json:"step_s"`
	Destination int    `json:"destination"` // request set: the benchmark mix of this destination
	Requests    int    `json:"requests"`    // how many distinct requests (default 5000)
}

func (s *Server) validate(tr *TestRequest) (string, error) {
	target, err := NormalizeTarget(tr.Target)
	if err != nil {
		return "", fmt.Errorf("target: %w", err)
	}
	// TODO(ownership proof): any target outside the allow-list must first prove it is the
	// requester's (a token at /.well-known/zcbe-challenge or a DNS TXT record, as ACME), behind a
	// login, with a cool-down per target and an audit log (docs/design/load-suite.md). Until then
	// only our own nodes can be loaded.
	if !s.allow[target] {
		return "", fmt.Errorf("%w: %s (ownership proof is not implemented yet)", errNotAllowed, target)
	}
	if len(tr.Rates) == 0 {
		return "", errors.New("rates: at least one")
	}
	for _, r := range tr.Rates {
		if r <= 0 || r > s.cfg.MaxRate {
			return "", fmt.Errorf("rate %d out of range 1..%d", r, s.cfg.MaxRate)
		}
	}
	if tr.StepS == 0 {
		tr.StepS = 10
	}
	step := time.Duration(tr.StepS) * time.Second
	if tr.StepS < 1 || step > s.cfg.MaxStep {
		return "", fmt.Errorf("step_s %d out of range 1..%.0f", tr.StepS, s.cfg.MaxStep.Seconds())
	}
	if total := time.Duration(len(tr.Rates)) * step; total > s.cfg.MaxDuration {
		return "", fmt.Errorf("ladder lasts %v, cap is %v", total, s.cfg.MaxDuration)
	}
	if tr.Destination < 0 {
		return "", errors.New("destination must be >= 0")
	}
	if tr.Requests == 0 {
		tr.Requests = 5000
	}
	if tr.Requests < 1 || tr.Requests > 50_000 {
		return "", errors.New("requests out of range 1..50000")
	}
	return target, nil
}

func (s *Server) create(w http.ResponseWriter, r *http.Request) {
	var tr TestRequest
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&tr); err != nil {
		httpError(w, http.StatusBadRequest, "body: "+err.Error())
		return
	}
	target, err := s.validate(&tr)
	if err != nil {
		code := http.StatusBadRequest
		if errors.Is(err, errNotAllowed) {
			code = http.StatusForbidden
		}
		httpError(w, code, err.Error())
		return
	}

	s.mu.Lock()
	if s.running >= s.cfg.MaxConcurrent {
		s.mu.Unlock()
		w.Header().Set("Retry-After", "10")
		httpError(w, http.StatusTooManyRequests, "another test is running, retry later")
		return
	}
	s.running++
	t := &test{id: newID(), target: target, created: time.Now().UTC(), changed: make(chan struct{})}
	s.tests[t.id] = t
	s.order = append(s.order, t.id)
	s.evictLocked()
	s.mu.Unlock()

	paths := mix.Paths(tr.Destination, tr.Requests)
	reqs := make([]string, len(paths))
	for i, p := range paths {
		reqs[i] = target + p
	}
	cfg := runner.Config{
		Target: target, Requests: reqs, Rates: tr.Rates, Step: time.Duration(tr.StepS) * time.Second,
		RequestSet: fmt.Sprintf("destination %d, benchmark mix", tr.Destination),
		Timeout:    s.cfg.Timeout, MaxInFlight: s.cfg.MaxInFlight, RTTURL: target + "/health",
		Label:    s.cfg.Label,
		Criteria: runner.Criteria{MinAchieved: 0.95, MaxErrorsPct: 1},
		OnTick:   func(tk runner.Tick) { t.publish("tick", tk) },
		OnStep:   func(st runner.Step) { t.publish("step", st) },
	}
	log.Printf("test %s: %s rates %v step %ds destination %d", t.id, target, tr.Rates, tr.StepS, tr.Destination)
	go func() {
		res, err := runner.Run(s.ctx, cfg)
		if err != nil {
			t.finish("error", map[string]string{"error": err.Error()}, nil)
		} else {
			t.finish("result", res, res)
		}
		s.mu.Lock()
		s.running--
		s.mu.Unlock()
		log.Printf("test %s: done", t.id)
	}()

	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Location", "/tests/"+t.id)
	w.WriteHeader(http.StatusCreated)
	json.NewEncoder(w).Encode(map[string]string{"id": t.id, "events": "/tests/" + t.id + "/events", "result": "/tests/" + t.id})
}

// evictLocked forgets the oldest finished tests beyond cfg.Keep.
func (s *Server) evictLocked() {
	for len(s.order) > s.cfg.Keep {
		evicted := false
		for i, id := range s.order {
			if s.tests[id].isDone() {
				delete(s.tests, id)
				s.order = append(s.order[:i], s.order[i+1:]...)
				evicted = true
				break
			}
		}
		if !evicted {
			return
		}
	}
}

func (s *Server) lookup(r *http.Request) *test {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.tests[r.PathValue("id")]
}

func (s *Server) get(w http.ResponseWriter, r *http.Request) {
	t := s.lookup(r)
	if t == nil {
		httpError(w, http.StatusNotFound, "no such test")
		return
	}
	t.mu.Lock()
	body := map[string]any{"id": t.id, "target": t.target, "created": t.created, "done": t.done, "result": t.result}
	t.mu.Unlock()
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(body)
}

// events streams the test's events as SSE: everything so far, then live ones until the result.
func (s *Server) events(w http.ResponseWriter, r *http.Request) {
	t := s.lookup(r)
	if t == nil {
		httpError(w, http.StatusNotFound, "no such test")
		return
	}
	fl, ok := w.(http.Flusher)
	if !ok {
		httpError(w, http.StatusInternalServerError, "streaming unsupported")
		return
	}
	h := w.Header()
	h.Set("Content-Type", "text/event-stream")
	h.Set("Cache-Control", "no-cache")
	h.Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)
	fl.Flush()
	next := 0
	for {
		t.mu.Lock()
		evs, done, changed := t.events[next:], t.done, t.changed
		t.mu.Unlock()
		for _, e := range evs {
			fmt.Fprintf(w, "id: %d\nevent: %s\ndata: %s\n\n", next, e.name, e.data)
			next++
		}
		fl.Flush()
		if done {
			return
		}
		select {
		case <-changed:
		case <-r.Context().Done():
			return
		case <-time.After(15 * time.Second):
			fmt.Fprint(w, ": keep-alive\n\n") // proxies drop silent streams
		}
	}
}

type event struct {
	name string
	data []byte
}

type test struct {
	id      string
	target  string
	created time.Time

	mu      sync.Mutex
	events  []event
	done    bool
	result  *runner.Result
	changed chan struct{} // closed and replaced on every new event
}

func (t *test) publish(name string, v any) { t.add(name, v, false, nil) }

func (t *test) finish(name string, v any, res *runner.Result) { t.add(name, v, true, res) }

func (t *test) add(name string, v any, done bool, res *runner.Result) {
	data, err := json.Marshal(v)
	if err != nil {
		data, _ = json.Marshal(map[string]string{"error": err.Error()})
	}
	t.mu.Lock()
	t.events = append(t.events, event{name, data})
	if done {
		t.done, t.result = true, res
	}
	close(t.changed)
	t.changed = make(chan struct{})
	t.mu.Unlock()
}

func (t *test) isDone() bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.done
}

func newID() string {
	b := make([]byte, 8)
	rand.Read(b)
	return hex.EncodeToString(b)
}

func httpError(w http.ResponseWriter, code int, msg string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(map[string]string{"error": msg})
}
