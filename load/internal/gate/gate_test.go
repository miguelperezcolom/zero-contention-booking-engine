package gate

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"zcbe-load/internal/serve"
)

type fakeScaler struct {
	mu       sync.Mutex
	replicas map[string]int
	calls    []string
}

func (f *fakeScaler) Replicas(_ context.Context, name string) (int, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.replicas[name], nil
}

func (f *fakeScaler) Scale(_ context.Context, name string, n int) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.replicas[name] = n
	f.calls = append(f.calls, name+"="+string(rune('0'+n)))
	return nil
}

// fakeBackend is the generator: /config with warming and running as set, POST /tests answers 201.
type fakeBackend struct {
	mu      sync.Mutex
	up      bool
	warming bool
	running bool
	tests   int
}

func (b *fakeBackend) handler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b.mu.Lock()
		defer b.mu.Unlock()
		if !b.up {
			http.Error(w, "down", http.StatusBadGateway)
			return
		}
		w.Header().Set("Access-Control-Allow-Origin", "https://site") // the gate must drop it
		switch {
		case r.URL.Path == "/config":
			running := []any{}
			if b.running {
				running = append(running, map[string]any{"id": "abc"})
			}
			json.NewEncoder(w).Encode(map[string]any{"warming": b.warming, "running": running, "targets": []string{"t"}, "max_rate": 5000})
		case r.URL.Path == "/tests" && r.Method == http.MethodPost:
			b.tests++
			w.WriteHeader(http.StatusCreated)
			w.Write([]byte(`{"id":"0123456789abcdef"}`))
		default:
			http.NotFound(w, r)
		}
	})
}

type world struct {
	t       *testing.T
	now     time.Time
	scaler  *fakeScaler
	backend *fakeBackend
	gate    *Gate
	audit   *bytes.Buffer
	dir     string
}

func newWorld(t *testing.T, replicas int) *world {
	w := &world{t: t, now: time.Date(2026, 12, 7, 10, 0, 0, 0, time.UTC), backend: &fakeBackend{},
		scaler: &fakeScaler{replicas: map[string]int{"gen": replicas, "java": replicas, "rust": replicas}},
		audit:  &bytes.Buffer{}, dir: t.TempDir()}
	srv := httptest.NewServer(w.backend.handler())
	t.Cleanup(srv.Close)
	g, err := New(Config{Backend: srv.URL, Generator: "gen", Deployments: []string{"java", "rust", "gen"},
		Idle: 20 * time.Minute, Scaler: w.scaler, Results: serve.NewResults(w.dir), Audit: w.audit,
		CORSOrigins: []string{"https://site"}, Now: func() time.Time { return w.now }})
	if err != nil {
		t.Fatal(err)
	}
	w.gate = g
	return w
}

func (w *world) do(method, path, body string) (*httptest.ResponseRecorder, map[string]any) {
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	r.Header.Set("Origin", "https://site")
	rec := httptest.NewRecorder()
	w.gate.Handler().ServeHTTP(rec, r)
	var m map[string]any
	json.Unmarshal(rec.Body.Bytes(), &m)
	return rec, m
}

func (w *world) machine() string {
	_, m := w.do("GET", "/config", "")
	s, _ := m["machine"].(string)
	return s
}

func TestStartWarmUseAndSwitchOffWhenIdle(t *testing.T) {
	w := newWorld(t, 0)
	w.gate.Refresh(context.Background())
	if got := w.machine(); got != Off {
		t.Fatalf("machine %q, want off", got)
	}
	if rec, _ := w.do("POST", "/tests", `{}`); rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("POST /tests while off: %d", rec.Code)
	}

	rec, m := w.do("POST", "/machine/start", "")
	if rec.Code != http.StatusAccepted || m["machine"] != Starting {
		t.Fatalf("start: %d %v", rec.Code, m)
	}
	if w.scaler.replicas["gen"] != 1 || w.scaler.replicas["java"] != 1 || w.scaler.replicas["rust"] != 1 {
		t.Fatalf("not scaled up: %v", w.scaler.replicas)
	}
	if !strings.Contains(w.audit.String(), `"event":"machine-on"`) {
		t.Fatalf("audit: %s", w.audit)
	}
	w.gate.Refresh(context.Background()) // generator not answering yet
	if got := w.machine(); got != Starting {
		t.Fatalf("machine %q, want starting", got)
	}

	w.backend.up, w.backend.warming = true, true
	w.now = w.now.Add(3 * time.Minute)
	w.gate.Refresh(context.Background())
	if got := w.machine(); got != Warming {
		t.Fatalf("machine %q, want warming", got)
	}

	w.backend.warming = false
	rec, m = w.do("GET", "/config", "")
	if m["machine"] != On || m["max_rate"] != float64(5000) {
		t.Fatalf("config when on: %v", m)
	}
	if n := len(rec.Header().Values("Access-Control-Allow-Origin")); n != 1 {
		t.Fatalf("Access-Control-Allow-Origin %d times", n)
	}
	rec, _ = w.do("POST", "/tests", `{"target":"t"}`)
	if rec.Code != http.StatusCreated || w.backend.tests != 1 {
		t.Fatalf("POST /tests proxied: %d, backend saw %d", rec.Code, w.backend.tests)
	}
	if n := len(rec.Header().Values("Access-Control-Allow-Origin")); n != 1 {
		t.Fatalf("proxied answer: Access-Control-Allow-Origin %d times", n)
	}

	// a running test keeps the machine on, however long it has been
	w.backend.running = true
	w.now = w.now.Add(25 * time.Minute)
	w.gate.Refresh(context.Background())
	if got := w.machine(); got != On {
		t.Fatalf("machine %q with a test running, want on", got)
	}

	// then 20 idle minutes: off
	w.backend.running = false
	w.now = w.now.Add(19 * time.Minute)
	w.gate.Refresh(context.Background())
	if w.scaler.replicas["gen"] != 1 {
		t.Fatal("switched off before the idle time")
	}
	_, m = w.do("GET", "/config", "")
	if left := m["idle_off_s"].(float64); left != 60 {
		t.Fatalf("idle_off_s %v, want 60", left)
	}
	w.now = w.now.Add(time.Minute)
	w.gate.Refresh(context.Background())
	if w.scaler.replicas["gen"] != 0 || w.scaler.replicas["java"] != 0 || w.scaler.replicas["rust"] != 0 {
		t.Fatalf("not switched off: %v", w.scaler.replicas)
	}
	if got := w.machine(); got != Off {
		t.Fatalf("machine %q, want off", got)
	}
	if !strings.Contains(w.audit.String(), `"event":"machine-off"`) {
		t.Fatalf("audit: %s", w.audit)
	}
}

func TestStartReadsTheClusterNotTheCachedState(t *testing.T) {
	w := newWorld(t, 0) // no Refresh yet: the cached state says starting
	if rec, _ := w.do("POST", "/machine/start", ""); rec.Code != http.StatusAccepted {
		t.Fatalf("start: %d", rec.Code)
	}
	if w.scaler.replicas["gen"] != 1 {
		t.Fatal("not scaled up")
	}
	calls := len(w.scaler.calls)
	if rec, m := w.do("POST", "/machine/start", ""); rec.Code != http.StatusOK || m["machine"] != Starting {
		t.Fatalf("second start: %d %v", rec.Code, m)
	}
	if len(w.scaler.calls) != calls {
		t.Fatal("a second start scaled again")
	}
}

func TestResultsAreServedWhileTheMachineIsOff(t *testing.T) {
	w := newWorld(t, 0)
	w.gate.Refresh(context.Background())
	rec := serve.Record{ID: "0123456789abcdef", Target: "http://t", Note: "n"}
	body, _ := json.Marshal(rec)
	in := httptest.NewRecorder()
	w.gate.InternalHandler().ServeHTTP(in, httptest.NewRequest("POST", "/internal/results", bytes.NewReader(body)))
	if in.Code != http.StatusNoContent {
		t.Fatalf("internal results: %d %s", in.Code, in.Body)
	}
	got, _ := w.do("GET", "/results/0123456789abcdef", "")
	if got.Code != http.StatusOK || !strings.Contains(got.Body.String(), `"target": "http://t"`) {
		t.Fatalf("result while off: %d %s", got.Code, got.Body)
	}
	if got, _ := w.do("GET", "/results/fedcba9876543210", ""); got.Code != http.StatusNotFound {
		t.Fatalf("unknown result: %d", got.Code)
	}
	if got, _ := w.do("GET", "/results/..%2Fetc", ""); got.Code != http.StatusNotFound {
		t.Fatalf("bad id: %d", got.Code)
	}

	line := httptest.NewRecorder()
	w.gate.InternalHandler().ServeHTTP(line, httptest.NewRequest("POST", "/internal/audit", strings.NewReader(`{"event":"started"}`+"\n")))
	bad := httptest.NewRecorder()
	w.gate.InternalHandler().ServeHTTP(bad, httptest.NewRequest("POST", "/internal/audit", strings.NewReader("not json")))
	if line.Code != http.StatusNoContent || bad.Code != http.StatusBadRequest {
		t.Fatalf("audit: %d / %d", line.Code, bad.Code)
	}
	if b, _ := io.ReadAll(w.audit); !bytes.HasSuffix(b, []byte(`{"event":"started"}`+"\n")) {
		t.Fatalf("audit log: %q", b)
	}
}
