// Package gate is the always-on front of a load-test machine that is switched off when idle.
//
// The generator (zcbe-load serve) and its target nodes run on a machine of their own, which costs
// money while it exists. The gate is small and runs on the shared nodes: it answers GET /config
// with the machine's state (off, starting, warming, on), starts the machine on POST /machine/start
// (scales the deployments to one replica: the cluster autoscaler adds the machine), proxies the
// test API to the generator while it is up, and scales everything back to zero after Idle without
// a test (the autoscaler then removes the machine). Results and the audit log live on the gate's
// volume, so a shared result link works while the machine is off.
package gate

import (
	"context"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"net/http/httputil"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"

	"zcbe-load/internal/serve"
)

// Machine states, as GET /config reports them in "machine".
const (
	Off      = "off"      // scaled to zero
	Starting = "starting" // scaled up, the generator does not answer yet (machine being added, pods starting)
	Warming  = "warming"  // the generator answers and is warming the targets up: tests refused
	On       = "on"       // ready for tests
)

// Config of the gate.
type Config struct {
	Backend     string        // the generator's base URL, e.g. http://zcbe-load.zcbe-demo.svc.cluster.local
	Generator   string        // its deployment: its desired replicas say whether the machine is wanted
	Deployments []string      // every deployment of the machine (the generator and the targets)
	Idle        time.Duration // switched off after this long without a test
	Poll        time.Duration // state refresh
	Scaler      Scaler
	Results     serve.Results
	Audit       io.Writer // audit log (the generator's lines and the gate's own); nil = discard
	CORSOrigins []string
	Now         func() time.Time
}

// Gate holds the machine state.
type Gate struct {
	cfg     Config
	proxy   *httputil.ReverseProxy
	client  *http.Client
	auditMu sync.Mutex

	mu       sync.Mutex
	state    string
	since    time.Time // of the current state
	activity time.Time // last test started or running, or machine start
	running  bool      // a test is running on the generator
}

// New starts in the state the cluster is in at the first Refresh (until then: starting).
func New(cfg Config) (*Gate, error) {
	u, err := url.Parse(cfg.Backend)
	if err != nil {
		return nil, err
	}
	if cfg.Now == nil {
		cfg.Now = time.Now
	}
	if cfg.Poll <= 0 {
		cfg.Poll = 10 * time.Second
	}
	if cfg.Audit == nil {
		cfg.Audit = io.Discard
	}
	p := httputil.NewSingleHostReverseProxy(u)
	p.FlushInterval = -1 // SSE: every event at once
	p.ModifyResponse = func(rs *http.Response) error {
		for k := range rs.Header { // the gate answers CORS itself: never twice
			if strings.HasPrefix(k, "Access-Control-") {
				rs.Header.Del(k)
			}
		}
		rs.Header.Del("Vary")
		return nil
	}
	p.ErrorHandler = func(w http.ResponseWriter, r *http.Request, err error) {
		writeJSON(w, http.StatusServiceUnavailable, map[string]string{"error": "the load generator does not answer: " + err.Error()})
	}
	now := cfg.Now()
	return &Gate{cfg: cfg, proxy: p, client: &http.Client{Timeout: 3 * time.Second},
		state: Starting, since: now, activity: now}, nil
}

// Run refreshes the state every Poll until ctx ends.
func (g *Gate) Run(ctx context.Context) {
	for {
		g.Refresh(ctx)
		select {
		case <-ctx.Done():
			return
		case <-time.After(g.cfg.Poll):
		}
	}
}

// backendConfig is GET /config of the generator, raw and the fields the gate reads.
func (g *Gate) backendConfig(ctx context.Context) (map[string]any, error) {
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, strings.TrimRight(g.cfg.Backend, "/")+"/config", nil)
	rs, err := g.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer rs.Body.Close()
	if rs.StatusCode != http.StatusOK {
		return nil, &httpStatus{rs.StatusCode}
	}
	var cfg map[string]any
	if err := json.NewDecoder(io.LimitReader(rs.Body, 1<<20)).Decode(&cfg); err != nil {
		return nil, err
	}
	return cfg, nil
}

type httpStatus struct{ code int }

func (e *httpStatus) Error() string { return http.StatusText(e.code) }

// Refresh reads the cluster and the generator, and switches the machine off when it has been idle.
func (g *Gate) Refresh(ctx context.Context) {
	want, err := g.cfg.Scaler.Replicas(ctx, g.cfg.Generator)
	if err != nil {
		log.Printf("gate: %s replicas: %v", g.cfg.Generator, err)
		return
	}
	var cfg map[string]any
	if want > 0 {
		cfg, _ = g.backendConfig(ctx)
	}
	g.mu.Lock()
	now := g.cfg.Now()
	switch {
	case want == 0:
		g.set(Off, now)
		g.running = false
	case cfg == nil:
		g.set(Starting, now)
	default:
		g.observe(cfg, now)
	}
	idle := want > 0 && !g.running && now.Sub(g.activity) >= g.cfg.Idle
	g.mu.Unlock()
	if idle {
		g.switchOff(ctx, "idle")
	}
}

// observe updates the state from the generator's /config. Caller holds g.mu.
func (g *Gate) observe(cfg map[string]any, now time.Time) {
	running, _ := cfg["running"].([]any)
	g.running = len(running) > 0
	if g.running {
		g.activity = now
	}
	if w, _ := cfg["warming"].(bool); w {
		g.set(Warming, now)
	} else {
		g.set(On, now)
	}
}

// set changes the state, keeping since when it stays the same. Caller holds g.mu.
func (g *Gate) set(state string, now time.Time) {
	if g.state != state {
		log.Printf("gate: machine %s -> %s", g.state, state)
		g.state, g.since = state, now
	}
}

func (g *Gate) switchOff(ctx context.Context, why string) {
	for _, d := range g.cfg.Deployments {
		if err := g.cfg.Scaler.Scale(ctx, d, 0); err != nil {
			log.Printf("gate: scale %s to 0: %v", d, err)
			return
		}
	}
	g.mu.Lock()
	g.set(Off, g.cfg.Now())
	g.running = false
	g.mu.Unlock()
	g.audit(nil, map[string]any{"event": "machine-off", "reason": why})
}

// Handler is the public API (behind the ingress):
//
//	GET  /config           the generator's /config plus "machine" (off, starting, warming, on) and
//	                       "idle_off_s"; while the machine is not up: the state only
//	POST /machine/start    start the machine (202), idempotent
//	*    /tests...         proxied to the generator while the machine is up; 503 otherwise
//	GET  /results/{id}     from the gate's volume (any state); else from the generator if up
//	GET  /healthz
func (g *Gate) Handler() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("GET /config", g.config)
	m.HandleFunc("POST /machine/start", g.start)
	m.HandleFunc("/tests", g.tests)
	m.HandleFunc("/tests/", g.tests)
	m.HandleFunc("GET /results/{id}", g.result)
	m.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok\n")) })
	return g.cors(m)
}

// InternalHandler is for the generator only (a port that no ingress exposes):
//
//	POST /internal/results  a finished result (serve.Record JSON), kept on the gate's volume
//	POST /internal/audit    one audit line, appended to the gate's audit log
func (g *Gate) InternalHandler() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /internal/results", func(w http.ResponseWriter, r *http.Request) {
		var rec serve.Record
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 32<<20)).Decode(&rec); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
			return
		}
		if err := g.cfg.Results.Save(&rec); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		w.WriteHeader(http.StatusNoContent)
	})
	m.HandleFunc("POST /internal/audit", func(w http.ResponseWriter, r *http.Request) {
		line, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 64<<10))
		if err != nil || !json.Valid(line) {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "one JSON line expected"})
			return
		}
		g.writeAudit(line)
		w.WriteHeader(http.StatusNoContent)
	})
	return m
}

func (g *Gate) snapshot() (state string, since, activity time.Time, running bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	return g.state, g.since, g.activity, g.running
}

func (g *Gate) idleOff(activity time.Time, running bool) int {
	if running {
		return int(g.cfg.Idle.Seconds())
	}
	left := g.cfg.Idle - g.cfg.Now().Sub(activity)
	return max(0, int(left.Seconds()))
}

func (g *Gate) config(w http.ResponseWriter, r *http.Request) {
	state, _, _, _ := g.snapshot()
	var cfg map[string]any
	if state != Off {
		if c, err := g.backendConfig(r.Context()); err == nil {
			cfg = c
			g.mu.Lock()
			g.observe(c, g.cfg.Now())
			g.mu.Unlock()
		}
	}
	state, since, activity, running := g.snapshot()
	if cfg == nil || (state != On && state != Warming) {
		cfg = map[string]any{"running": []any{}, "targets": []any{}}
	}
	cfg["machine"] = state
	cfg["machine_since"] = since.UTC().Format(time.RFC3339)
	cfg["idle_off_s"] = g.idleOff(activity, running)
	cfg["idle_s"] = int(g.cfg.Idle.Seconds())
	writeJSON(w, http.StatusOK, cfg)
}

func (g *Gate) start(w http.ResponseWriter, r *http.Request) {
	g.mu.Lock()
	g.activity = g.cfg.Now()
	g.mu.Unlock()
	want, err := g.cfg.Scaler.Replicas(r.Context(), g.cfg.Generator) // the cluster, not the cached state
	if err != nil {
		log.Printf("gate: %s replicas: %v", g.cfg.Generator, err)
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "could not read the machine's state"})
		return
	}
	if want > 0 { // already wanted: report where it is
		g.mu.Lock()
		if g.state == Off {
			g.set(Starting, g.cfg.Now())
		}
		state := g.state
		g.mu.Unlock()
		writeJSON(w, http.StatusOK, map[string]string{"machine": state})
		return
	}
	for _, d := range g.cfg.Deployments {
		if err := g.cfg.Scaler.Scale(r.Context(), d, 1); err != nil {
			log.Printf("gate: scale %s to 1: %v", d, err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "could not start the machine"})
			return
		}
	}
	g.mu.Lock()
	g.set(Starting, g.cfg.Now())
	g.mu.Unlock()
	g.audit(r, map[string]any{"event": "machine-on"})
	writeJSON(w, http.StatusAccepted, map[string]string{"machine": Starting})
}

func (g *Gate) tests(w http.ResponseWriter, r *http.Request) {
	state, _, _, _ := g.snapshot()
	if state != On && state != Warming {
		writeJSON(w, http.StatusServiceUnavailable, map[string]string{"machine": state,
			"error": "the test machine is " + state + ": start it first (POST /machine/start)"})
		return
	}
	if r.Method == http.MethodPost && r.URL.Path == "/tests" {
		g.mu.Lock()
		g.activity = g.cfg.Now()
		g.mu.Unlock()
	}
	g.proxy.ServeHTTP(w, r)
}

func (g *Gate) result(w http.ResponseWriter, r *http.Request) {
	if b, err := g.cfg.Results.Load(r.PathValue("id")); err == nil {
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "public, max-age=86400, immutable")
		w.Write(b)
		return
	}
	if state, _, _, _ := g.snapshot(); state == On || state == Warming {
		g.proxy.ServeHTTP(w, r)
		return
	}
	writeJSON(w, http.StatusNotFound, map[string]string{"error": "no such result"})
}

func (g *Gate) audit(r *http.Request, e map[string]any) {
	e["time"] = g.cfg.Now().UTC()
	if r != nil {
		e["remote"] = r.RemoteAddr
		if f := r.Header.Get("X-Forwarded-For"); f != "" {
			e["forwarded_for"] = f
		}
	}
	b, _ := json.Marshal(e)
	g.writeAudit(b)
}

func (g *Gate) writeAudit(line []byte) {
	line = []byte(strings.TrimRight(string(line), "\n") + "\n")
	g.auditMu.Lock()
	g.cfg.Audit.Write(line)
	g.auditMu.Unlock()
}

func (g *Gate) cors(next http.Handler) http.Handler {
	if len(g.cfg.CORSOrigins) == 0 {
		return next
	}
	any := slices.Contains(g.cfg.CORSOrigins, "*")
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if o := r.Header.Get("Origin"); o != "" && (any || slices.Contains(g.cfg.CORSOrigins, o)) {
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

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}
