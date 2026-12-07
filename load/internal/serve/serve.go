// Package serve is the hosted mode: it accepts tests over HTTP and streams their progress as
// Server-Sent Events. Targets of the allow-list (our own nodes) are loaded as they are; any other
// target must prove it belongs to the requester first (proof.go), and only if the service was
// started with --accept-proven-targets. There is no login yet, so it must only be reachable from
// where its operator decides (inside the cluster, or behind an authenticating proxy).
package serve

import (
	"context"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"zcbe-load/internal/mix"
	"zcbe-load/internal/runner"
)

// Config of the hosted service.
type Config struct {
	Allow         []string      // targets that may be loaded without a proof (our nodes; base URLs)
	MaxRate       int           // highest rate a test may offer
	MaxDuration   time.Duration // longest ladder (steps × step duration)
	MaxStep       time.Duration // longest step
	MaxConcurrent int           // tests running at the same time
	Timeout       time.Duration // per request
	MaxInFlight   int
	Label         string // where the service runs, e.g. "Hetzner fsn1 (Cloudfleet)"
	Keep          int    // finished tests kept in memory

	// Targets outside the allow-list: refused unless AcceptProven, and then only with a proof.
	AcceptProven bool
	AllowPrivate bool          // let proven targets resolve to private/loopback addresses (local tests only)
	Secret       []byte        // HMAC key of the challenge tokens (LoadSecret); random if nil
	ProofTimeout time.Duration // for the proof check (5 s)
	LookupTXT    func(ctx context.Context, name string) ([]string, error)

	Cooldown    time.Duration // after a test ends, its origin cannot be loaded again for this long
	ResultsDir  string        // finished results as <id>.json ("" = memory only)
	Audit       *Audit        // nil = no audit log
	CORSOrigins []string      // browser origins allowed to call the API ("*" = any)
	Sink        *Sink         // finished results also go to the gate (nil = none)
}

// Server holds the tests in memory (the last Keep finished ones) and, with ResultsDir, the results
// on disk.
type Server struct {
	cfg      Config
	allow    map[string]bool
	ctx      context.Context
	prover   *prover
	store    store
	audit    *Audit
	mu       sync.Mutex
	tests    map[string]*test
	order    []string
	running  int
	busy     map[string]bool      // origin → a test is running on it
	coolTill map[string]time.Time // origin → no new test before
	warming  bool                 // WarmUp running: tests refused
}

// New validates the configuration. ctx cancels every running test.
func New(ctx context.Context, cfg Config) (*Server, error) {
	if len(cfg.Allow) == 0 && !cfg.AcceptProven {
		return nil, errors.New("serve needs at least one --allow-target (or --accept-proven-targets)")
	}
	if cfg.MaxConcurrent <= 0 {
		cfg.MaxConcurrent = 1
	}
	if cfg.Keep <= 0 {
		cfg.Keep = 100
	}
	if cfg.ProofTimeout <= 0 {
		cfg.ProofTimeout = 5 * time.Second
	}
	if cfg.Secret == nil {
		cfg.Secret = randomBytes(32)
	}
	if cfg.LookupTXT == nil {
		cfg.LookupTXT = net.DefaultResolver.LookupTXT
	}
	if cfg.Audit == nil {
		cfg.Audit = NewAudit(nil)
	}
	if cfg.ResultsDir != "" {
		if err := os.MkdirAll(cfg.ResultsDir, 0o755); err != nil {
			return nil, fmt.Errorf("results dir: %w", err)
		}
	}
	s := &Server{cfg: cfg, allow: map[string]bool{}, ctx: ctx, tests: map[string]*test{},
		busy: map[string]bool{}, coolTill: map[string]time.Time{}, store: store{cfg.ResultsDir}, audit: cfg.Audit}
	for _, a := range cfg.Allow {
		n, err := NormalizeTarget(a)
		if err != nil {
			return nil, fmt.Errorf("allow-target %q: %w", a, err)
		}
		s.allow[n] = true
	}
	s.prover = &prover{
		secret:    cfg.Secret,
		client:    guardedClient(runner.NewClient(4, cfg.ProofTimeout), cfg.AllowPrivate),
		lookupTXT: cfg.LookupTXT,
		timeout:   cfg.ProofTimeout,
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

// Handler routes the API:
//
//	GET  /config             caps and the allow-listed targets
//	POST /challenges         the token a target must publish before it can be loaded
//	POST /tests              start a test
//	GET  /tests/{id}         its status (and result once done)
//	GET  /tests/{id}/events  SSE: tick, step, then result or error
//	POST /tests/{id}/stop    stop it (header X-Stop-Key: the stop_key its POST /tests answered)
//	GET  /results/{id}       the persisted, shareable result
//	GET  /healthz
func (s *Server) Handler() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("GET /config", s.config)
	m.HandleFunc("POST /challenges", s.challenge)
	m.HandleFunc("POST /tests", s.create)
	m.HandleFunc("GET /tests/{id}", s.get)
	m.HandleFunc("GET /tests/{id}/events", s.events)
	m.HandleFunc("POST /tests/{id}/stop", s.stop)
	m.HandleFunc("GET /results/{id}", s.result)
	m.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok\n")) })
	return s.cors(m)
}

// cors lets the configured browser origins call the API (the web panel on another origin).
func (s *Server) cors(next http.Handler) http.Handler {
	if len(s.cfg.CORSOrigins) == 0 {
		return next
	}
	any := slices.Contains(s.cfg.CORSOrigins, "*")
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if o := r.Header.Get("Origin"); o != "" && (any || slices.Contains(s.cfg.CORSOrigins, o)) {
			h := w.Header()
			h.Set("Access-Control-Allow-Origin", o)
			h.Add("Vary", "Origin")
			h.Set("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
			h.Set("Access-Control-Allow-Headers", "Content-Type, X-Stop-Key")
			h.Set("Access-Control-Expose-Headers", "Location, Retry-After")
			h.Set("Access-Control-Max-Age", "600")
			if r.Method == http.MethodOptions {
				w.WriteHeader(http.StatusNoContent)
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

func (s *Server) config(w http.ResponseWriter, r *http.Request) {
	targets := make([]string, 0, len(s.allow))
	for t := range s.allow {
		targets = append(targets, t)
	}
	slices.Sort(targets)
	type running struct {
		ID      string    `json:"id"`
		Target  string    `json:"target"`
		Created time.Time `json:"created"`
		Rates   []int     `json:"rates"`
		StepS   int       `json:"step_s"`
		Events  string    `json:"events"`
	}
	run := []running{}
	s.mu.Lock()
	warming := s.warming
	for _, id := range s.order {
		if t := s.tests[id]; !t.isDone() {
			run = append(run, running{t.id, t.target, t.created, t.req.Rates, t.req.StepS, "/tests/" + t.id + "/events"})
		}
	}
	s.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{
		"running":         run,
		"targets":         targets,
		"accept_proven":   s.cfg.AcceptProven,
		"max_rate":        s.cfg.MaxRate,
		"max_duration_s":  s.cfg.MaxDuration.Seconds(),
		"max_step_s":      s.cfg.MaxStep.Seconds(),
		"max_concurrent":  s.cfg.MaxConcurrent,
		"cooldown_s":      s.cfg.Cooldown.Seconds(),
		"label":           s.cfg.Label,
		"results_persist": s.cfg.ResultsDir != "" || s.cfg.Sink != nil,
		"warming":         warming,
	})
}

// challenge answers the token for a target's origin (stateless: the same origin always gets the
// same token while the secret is the same).
func (s *Server) challenge(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Target string `json:"target"`
	}
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<10))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&body); err != nil {
		httpError(w, http.StatusBadRequest, "body: "+err.Error())
		return
	}
	target, err := NormalizeTarget(body.Target)
	if err != nil {
		httpError(w, http.StatusBadRequest, "target: "+err.Error())
		return
	}
	origin, _ := Origin(target)
	if s.allow[target] {
		writeJSON(w, http.StatusOK, Challenge{Target: target, Origin: origin, Exempt: true, Accepted: true,
			Note: "This target is one of ours (allow-list): no proof needed."})
		return
	}
	if !s.cfg.AcceptProven {
		s.audit.Log(r, AuditEntry{Event: "refused", Target: target, Origin: origin, Code: 403, Reason: "challenge: proven targets not accepted"})
		httpError(w, http.StatusForbidden, "this service only loads its own nodes (allow-list); run zcbe-load yourself to test another engine")
		return
	}
	c := s.prover.challenge(target, origin)
	c.Accepted = true
	s.audit.Log(r, AuditEntry{Event: "challenge", Target: target, Origin: origin})
	writeJSON(w, http.StatusOK, c)
}

// TestRequest is the body of POST /tests.
type TestRequest struct {
	Target      string `json:"target"`
	Rates       []int  `json:"rates"`
	StepS       int    `json:"step_s"`
	Destination int    `json:"destination"`      // request set: the benchmark mix of this destination
	Requests    int    `json:"requests"`         // how many distinct requests (default 5000)
	Hotels      int    `json:"hotels,omitempty"` // hotels in that destination, as stated by the requester (the id alone says nothing)
}

// validate checks the caps and normalizes the target. It does not decide whether the target may be
// loaded (allow-list or proof): create does.
func (s *Server) validate(tr *TestRequest) (string, error) {
	target, err := NormalizeTarget(tr.Target)
	if err != nil {
		return "", fmt.Errorf("target: %w", err)
	}
	if len(tr.Rates) == 0 {
		return "", errors.New("rates: at least one")
	}
	for i, r := range tr.Rates {
		if r <= 0 || r > s.cfg.MaxRate {
			return "", fmt.Errorf("rate %d out of range 1..%d", r, s.cfg.MaxRate)
		}
		if i > 0 && r <= tr.Rates[i-1] {
			return "", fmt.Errorf("rates must be ascending (%d after %d)", r, tr.Rates[i-1])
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
	if tr.Hotels < 0 || tr.Hotels > 1_000_000 {
		return "", errors.New("hotels out of range 0..1000000")
	}
	if tr.Requests < 1 || tr.Requests > 50_000 {
		return "", errors.New("requests out of range 1..50000")
	}
	return target, nil
}

// admitLocked says whether a test on origin may start now; if not, the seconds to wait.
func (s *Server) admitLocked(origin string, now time.Time) (int, string) {
	if s.warming {
		return 15, "the target nodes are warming up after the machine started, retry in a few seconds"
	}
	if s.running >= s.cfg.MaxConcurrent {
		return 10, "another test is running, retry later"
	}
	if s.busy[origin] {
		return 10, "a test on this target is running, retry later"
	}
	if till, ok := s.coolTill[origin]; ok {
		if now.Before(till) {
			wait := int(till.Sub(now).Seconds()) + 1
			return wait, fmt.Sprintf("cool-down: this target was loaded recently, retry in %d s", wait)
		}
		delete(s.coolTill, origin)
	}
	return 0, ""
}

func (s *Server) create(w http.ResponseWriter, r *http.Request) {
	var tr TestRequest
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&tr); err != nil {
		httpError(w, http.StatusBadRequest, "body: "+err.Error())
		return
	}
	refuse := func(code int, target, origin, msg string, retry int) {
		s.audit.Log(r, AuditEntry{Event: "refused", Target: target, Origin: origin, Code: code, Reason: msg,
			Rates: tr.Rates, StepS: tr.StepS, Destination: &tr.Destination})
		if retry > 0 {
			w.Header().Set("Retry-After", strconv.Itoa(retry))
		}
		httpError(w, code, msg)
	}
	target, err := s.validate(&tr)
	if err != nil {
		refuse(http.StatusBadRequest, tr.Target, "", err.Error(), 0)
		return
	}
	origin, _ := Origin(target)
	proof := "allow-list"
	allowed := s.allow[target]
	if !allowed && !s.cfg.AcceptProven {
		refuse(http.StatusForbidden, target, origin, fmt.Sprintf("%v: %s (this service only loads its own nodes)", errNotAllowed, target), 0)
		return
	}

	// cheap checks first, so that a refused request costs no proof check
	s.mu.Lock()
	retry, why := s.admitLocked(origin, time.Now())
	s.mu.Unlock()
	if retry > 0 {
		refuse(http.StatusTooManyRequests, target, origin, why, retry)
		return
	}
	if !allowed {
		method, err := s.prover.verify(r.Context(), origin)
		if err != nil {
			refuse(http.StatusForbidden, target, origin, err.Error()+" (POST /challenges for the token)", 0)
			return
		}
		proof = method
	}

	s.mu.Lock()
	if retry, why := s.admitLocked(origin, time.Now()); retry > 0 { // the proof took time: check again
		s.mu.Unlock()
		refuse(http.StatusTooManyRequests, target, origin, why, retry)
		return
	}
	s.running++
	s.busy[origin] = true
	tctx, cancel := context.WithCancel(s.ctx)
	t := &test{id: newID(), target: target, origin: origin, proof: proof, req: tr, created: time.Now().UTC(),
		changed: make(chan struct{}), cancel: cancel, stopKey: newID() + newID()}
	s.tests[t.id] = t
	s.order = append(s.order, t.id)
	s.evictLocked()
	s.mu.Unlock()

	paths := mix.Paths(tr.Destination, tr.Requests)
	reqs := make([]string, len(paths))
	for i, p := range paths {
		reqs[i] = target + p
	}
	client := runner.NewClient(s.cfg.MaxInFlight, s.cfg.Timeout)
	client.CheckRedirect = noRedirects // a 3xx counts as "other", it is never followed
	cpuURL := ""
	if allowed {
		cpuURL = target + "/v2/admin/cpu" // our nodes: requests per CPU-second
	} else {
		client = guardedClient(client, s.cfg.AllowPrivate)
	}
	set := fmt.Sprintf("destination %d, benchmark mix", tr.Destination)
	if tr.Hotels > 0 {
		set = fmt.Sprintf("destination %d (%d hotels, as stated by the requester), benchmark mix", tr.Destination, tr.Hotels)
	}
	cfg := runner.Config{
		Target: target, Requests: reqs, Rates: tr.Rates, Step: time.Duration(tr.StepS) * time.Second,
		RequestSet: set,
		Timeout:    s.cfg.Timeout, MaxInFlight: s.cfg.MaxInFlight, RTTURL: target + "/health", CPUURL: cpuURL,
		Label: s.cfg.Label, Client: client,
		Criteria: runner.Criteria{MinAchieved: 0.95, MaxErrorsPct: 1},
		OnTick: func(tk runner.Tick) {
			t.mu.Lock()
			t.ticks = append(t.ticks, tk)
			t.mu.Unlock()
			t.publish("tick", tk)
		},
		OnStep: func(st runner.Step) { t.publish("step", st) },
	}
	s.audit.Log(r, AuditEntry{Event: "started", Test: t.id, Target: target, Origin: origin, Proof: proof,
		Rates: tr.Rates, StepS: tr.StepS, Destination: &tr.Destination})
	log.Printf("test %s: %s (%s) rates %v step %ds destination %d", t.id, target, proof, tr.Rates, tr.StepS, tr.Destination)
	go s.run(tctx, t, cfg)

	w.Header().Set("Location", "/tests/"+t.id)
	writeJSON(w, http.StatusCreated, map[string]string{"id": t.id, "events": "/tests/" + t.id + "/events",
		"status": "/tests/" + t.id, "result": "/tests/" + t.id, "share": "/results/" + t.id, "proof": proof,
		"stop": "/tests/" + t.id + "/stop", "stop_key": t.stopKey})
}

func (s *Server) run(ctx context.Context, t *test, cfg runner.Config) {
	defer t.cancel()
	res, err := runner.Run(ctx, cfg)
	t.mu.Lock()
	stopped := t.stopped
	t.mu.Unlock()
	if stopped && res != nil {
		res.StopReason = "stopped by whoever started it"
	}
	rec := &Record{ID: t.id, Target: t.target, Origin: t.origin, Proof: t.proof, Request: t.req,
		Created: t.created, Finished: time.Now().UTC(), Note: recordNote, Result: res}
	t.mu.Lock()
	rec.Ticks = slices.Clone(t.ticks)
	t.mu.Unlock()
	entry := AuditEntry{Test: t.id, Target: t.target, Origin: t.origin, Proof: t.proof}
	if err != nil {
		rec.Error = err.Error()
		entry.Event, entry.Reason = "failed", err.Error()
	} else {
		entry.Event, entry.MaxSustained, entry.DurationS = "finished", &res.MaxSustainedRate, res.DurationS
	}
	if err := s.store.save(rec); err != nil {
		log.Printf("test %s: result not saved: %v", t.id, err)
	}
	if s.cfg.Sink != nil {
		go func() { // retries: must not hold the test slot
			if err := s.cfg.Sink.SaveResult(rec); err != nil {
				log.Printf("test %s: result not handed to the gate: %v", t.id, err)
			}
		}()
	}
	if err != nil {
		t.finish("error", map[string]string{"error": err.Error()}, rec)
	} else {
		t.finish("result", res, rec)
	}
	s.mu.Lock()
	s.running--
	delete(s.busy, t.origin)
	if s.cfg.Cooldown > 0 {
		s.coolTill[t.origin] = time.Now().Add(s.cfg.Cooldown)
	}
	s.mu.Unlock()
	s.audit.Log(nil, entry)
	log.Printf("test %s: done", t.id)
}

// evictLocked forgets the oldest finished tests beyond cfg.Keep (persisted results stay on disk).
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

// stop cancels a running test; the ladder ends within a moment and the result keeps what was measured.
func (s *Server) stop(w http.ResponseWriter, r *http.Request) {
	t := s.lookup(r)
	if t == nil {
		httpError(w, http.StatusNotFound, "no such test")
		return
	}
	if subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Stop-Key")), []byte(t.stopKey)) != 1 {
		httpError(w, http.StatusForbidden, "only whoever started the test can stop it")
		return
	}
	if t.isDone() {
		writeJSON(w, http.StatusOK, map[string]string{"id": t.id, "status": "already finished"})
		return
	}
	t.mu.Lock()
	t.stopped = true
	t.mu.Unlock()
	t.cancel()
	s.audit.Log(r, AuditEntry{Event: "stopped", Test: t.id, Target: t.target, Origin: t.origin})
	log.Printf("test %s: stopped", t.id)
	writeJSON(w, http.StatusAccepted, map[string]string{"id": t.id, "status": "stopping"})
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
	body := map[string]any{"id": t.id, "target": t.target, "proof": t.proof, "created": t.created, "done": t.done,
		"share": "/results/" + t.id}
	if t.record != nil {
		body["result"] = t.record.Result
		body["error"] = t.record.Error
	}
	t.mu.Unlock()
	writeJSON(w, http.StatusOK, body)
}

// result serves a finished test's record: from memory, else from the results directory.
func (s *Server) result(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !idPattern.MatchString(id) {
		httpError(w, http.StatusNotFound, "no such result")
		return
	}
	var data []byte
	if t := s.lookup(r); t != nil {
		t.mu.Lock()
		rec := t.record
		t.mu.Unlock()
		if rec == nil {
			httpError(w, http.StatusConflict, "test still running: follow /tests/"+id+"/events")
			return
		}
		data, _ = json.Marshal(rec)
	} else {
		b, err := s.store.load(id)
		if err != nil {
			httpError(w, http.StatusNotFound, "no such result")
			return
		}
		data = b
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "public, max-age=3600") // a finished result never changes
	w.Write(data)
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
	origin  string
	proof   string
	req     TestRequest
	created time.Time
	cancel  context.CancelFunc // stops the ladder (POST /tests/{id}/stop)
	stopKey string             // only whoever started the test may stop it
	stopped bool

	mu      sync.Mutex
	events  []event
	done    bool
	record  *Record
	ticks   []runner.Tick // the per-second series, kept in the record for the shared view
	changed chan struct{} // closed and replaced on every new event
}

func (t *test) publish(name string, v any) { t.add(name, v, false, nil) }

func (t *test) finish(name string, v any, rec *Record) { t.add(name, v, true, rec) }

func (t *test) add(name string, v any, done bool, rec *Record) {
	data, err := json.Marshal(v)
	if err != nil {
		data, _ = json.Marshal(map[string]string{"error": err.Error()})
	}
	t.mu.Lock()
	t.events = append(t.events, event{name, data})
	if done {
		t.done, t.record = true, rec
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

func newID() string { return hex.EncodeToString(randomBytes(8)) }

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func httpError(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, map[string]string{"error": msg})
}
