package runner

import (
	"bytes"
	"context"
	"math/rand"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestScheduleArrivalTimes(t *testing.T) {
	if Offset(0, 1000) != 0 || Offset(1000, 1000) != time.Second || Offset(1, 3) != 333_333_334 {
		t.Fatalf("offsets: %v %v %v", Offset(0, 1000), Offset(1000, 1000), Offset(1, 3))
	}
	if Total(500, 10*time.Second) != 5000 || Total(3, 1500*time.Millisecond) != 4 {
		t.Fatal("totals")
	}
	// evenly spaced: no drift after many periods (7/s does not divide a second)
	if Offset(7*3600, 7) != time.Hour {
		t.Fatalf("drift: %v", Offset(7*3600, 7))
	}
	if Due(0, 1000, 10) != 1 || Due(-time.Millisecond, 1000, 10) != 0 || Due(time.Hour, 1000, 10) != 10 {
		t.Fatal("due edges")
	}
	// Due and Offset agree: requests 0..Due-1 are due by elapsed, request Due is not yet
	r := rand.New(rand.NewSource(7))
	for k := 0; k < 100_000; k++ {
		rate := 1 + r.Intn(100_000)
		el := time.Duration(r.Int63n(int64(20 * time.Second)))
		n := Due(el, rate, 1<<62)
		if Offset(n-1, rate) > el || Offset(n, rate) <= el {
			t.Fatalf("rate %d elapsed %v: due %d, offsets %v %v", rate, el, n, Offset(n-1, rate), Offset(n, rate))
		}
	}
}

func TestSaturationRule(t *testing.T) {
	c := Criteria{MinAchieved: 0.95, MaxErrorsPct: 1, MaxP99Ms: 50}
	ok := Step{Offered: 1000, ServedRate: 990, ErrorsPct: 0.5, Latency: Latency{P99: 10}}
	if sat, why := c.Saturated(ok); sat {
		t.Fatalf("healthy step saturated: %s", why)
	}
	for name, s := range map[string]Step{
		"served": {Offered: 1000, ServedRate: 900, Latency: Latency{P99: 10}},
		"errors": {Offered: 1000, ServedRate: 990, ErrorsPct: 1.5, Latency: Latency{P99: 10}},
		"p99":    {Offered: 1000, ServedRate: 1000, Latency: Latency{P99: 60}},
	} {
		if sat, why := c.Saturated(s); !sat || !strings.Contains(why, map[string]string{"served": "served", "errors": "errors", "p99": "p99"}[name]) {
			t.Errorf("%s: saturated %v (%s)", name, sat, why)
		}
	}
	if sat, _ := (Criteria{MinAchieved: 0.95, MaxErrorsPct: 1}).Saturated(Step{Offered: 10, ServedRate: 10, Latency: Latency{P99: 1e6}}); sat {
		t.Fatal("p99 limit applied when not set")
	}
}

// serialServer serves one request at a time with a fixed service time; when shed is set it answers
// 503 at once instead of queueing (like the nodes' admission control with a zero-length queue).
func serialServer(service time.Duration, shed bool) *httptest.Server {
	var mu sync.Mutex
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/health" {
			http.NotFound(w, r)
			return
		}
		if shed {
			if !mu.TryLock() {
				w.WriteHeader(http.StatusServiceUnavailable)
				return
			}
		} else {
			mu.Lock()
		}
		time.Sleep(service)
		mu.Unlock()
		w.Write([]byte(`{"hotels":[]}`))
	}))
}

func ladder(t *testing.T, srv *httptest.Server, rates []int, step time.Duration, mod func(*Config)) *Result {
	t.Helper()
	cfg := Config{Target: srv.URL, Requests: []string{srv.URL + "/v2/hotel/available?destination=1"},
		RequestSet: "test", Rates: rates, Step: step, Timeout: 5 * time.Second, RTTURL: srv.URL + "/health",
		Criteria: Criteria{MinAchieved: 0.95, MaxErrorsPct: 1}}
	if mod != nil {
		mod(&cfg)
	}
	res, err := Run(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	var b bytes.Buffer
	res.Markdown(&b)
	t.Log("\n" + b.String())
	return res
}

// One request at a time × 2 ms ≈ 450 req/s: 100 and 200 req/s are served, 1000 req/s saturates.
func TestLadderDetectsSaturationOfAQueueingServer(t *testing.T) {
	srv := serialServer(2*time.Millisecond, false)
	defer srv.Close()
	var ticks atomic.Int32
	res := ladder(t, srv, []int{100, 200, 1000, 2000}, time.Second, func(c *Config) {
		c.OnTick = func(Tick) { ticks.Add(1) }
	})
	if len(res.Steps) != 3 || res.Steps[0].Saturated || res.Steps[1].Saturated || !res.Steps[2].Saturated {
		t.Fatalf("expected saturation at the third step, got %+v", res.Steps)
	}
	if res.MaxSustainedRate != 200 || res.SaturatedAt != 1000 || !strings.Contains(res.StopReason, "served") {
		t.Fatalf("max sustained %d, saturated at %d, reason %q", res.MaxSustainedRate, res.SaturatedAt, res.StopReason)
	}
	s := res.Steps[2]
	if s.ServedRate > 700 || s.OK != s.Sent {
		t.Fatalf("queueing server: served %.0f/s, ok %d of %d", s.ServedRate, s.OK, s.Sent)
	}
	// open model: the queue shows in the latency (requests wait ~1 s behind the backlog)
	if s.Latency.P99 < 300 {
		t.Fatalf("p99 %.1f ms does not show the queue", s.Latency.P99)
	}
	if !res.RTT.Fallback || res.RTT.Samples != 5 {
		t.Fatalf("rtt %+v", res.RTT)
	}
	if ticks.Load() < 2 {
		t.Fatalf("%d ticks", ticks.Load())
	}
}

func TestLadderDetectsSaturationOfASheddingServer(t *testing.T) {
	srv := serialServer(2*time.Millisecond, true)
	defer srv.Close()
	res := ladder(t, srv, []int{50, 1000}, time.Second, nil)
	if len(res.Steps) != 2 || res.Steps[0].Saturated || !res.Steps[1].Saturated {
		t.Fatalf("steps %+v", res.Steps)
	}
	s := res.Steps[1]
	if s.S503 == 0 || s.Status["503"] != s.S503 || !strings.Contains(s.Reason, "errors") {
		t.Fatalf("503s %d, reason %q", s.S503, s.Reason)
	}
}

func TestP99LimitStopsTheLadder(t *testing.T) {
	srv := serialServer(5*time.Millisecond, false)
	defer srv.Close()
	res := ladder(t, srv, []int{20, 40}, 500*time.Millisecond, func(c *Config) { c.Criteria.MaxP99Ms = 1 })
	if len(res.Steps) != 1 || !strings.Contains(res.StopReason, "p99") {
		t.Fatalf("steps %d, reason %q", len(res.Steps), res.StopReason)
	}
}

// With a single connection allowed, a closed-loop client would report ~10 ms per request. The open
// model keeps the 200/s schedule, so requests wait for the connection and their latency (from the
// intended start) grows to hundreds of ms: no coordinated omission.
func TestNoCoordinatedOmission(t *testing.T) {
	srv := serialServer(10*time.Millisecond, false)
	defer srv.Close()
	res := ladder(t, srv, []int{200}, 500*time.Millisecond, func(c *Config) { c.MaxInFlight = 1 })
	s := res.Steps[0]
	if s.Latency.Max < 300 || s.SendLagMaxMs < 300 || !s.Saturated {
		t.Fatalf("max latency %.1f ms, send lag max %.1f ms, saturated %v", s.Latency.Max, s.SendLagMaxMs, s.Saturated)
	}
}

func TestHealthEndpointUsedForRTT(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))
	defer srv.Close()
	res := ladder(t, srv, []int{10}, 200*time.Millisecond, nil)
	if res.RTT.Fallback || !strings.HasSuffix(res.RTT.URL, "/health") || res.Steps[0].Saturated {
		t.Fatalf("rtt %+v, step %+v", res.RTT, res.Steps[0])
	}
}

// A node that says it burns half a core: the step reports ~0.5 cores and 2xx per CPU-second.
func TestNodeCPUColumns(t *testing.T) {
	start := time.Now()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/v2/admin/cpu" {
			nanos := time.Since(start).Nanoseconds() / 2
			w.Write([]byte(`{"cpuNanos":` + strconv.FormatInt(nanos, 10) + `,"cpus":2,"cpuModel":"Test CPU","engine":"fake"}`))
			return
		}
		w.Write([]byte(`{"hotels":[]}`))
	}))
	defer srv.Close()
	res := ladder(t, srv, []int{200}, time.Second, func(c *Config) { c.CPUURL = srv.URL + "/v2/admin/cpu" })
	if res.Node == nil || res.Node.Model != "Test CPU" || res.Node.CPUs != 2 {
		t.Fatalf("node: %+v", res.Node)
	}
	s := res.Steps[0]
	if s.NodeCores < 0.45 || s.NodeCores > 0.55 {
		t.Fatalf("node cores %.2f, want ~0.5", s.NodeCores)
	}
	want := float64(s.OK) / s.NodeCPUSeconds
	if s.ReqPerCPUSecond < 0.99*want || s.ReqPerCPUSecond > 1.01*want || s.ReqPerCPUSecond < 300 {
		t.Fatalf("req per CPU-second %.0f (ok %d, cpu %.3f s)", s.ReqPerCPUSecond, s.OK, s.NodeCPUSeconds)
	}
	// a node without the endpoint: no columns, no error
	res = ladder(t, srv, []int{50}, 500*time.Millisecond, func(c *Config) { c.CPUURL = srv.URL + "/nope" })
	if res.Node != nil || res.Steps[0].NodeCPUSeconds != 0 {
		t.Fatalf("no endpoint: %+v %+v", res.Node, res.Steps[0])
	}
}
