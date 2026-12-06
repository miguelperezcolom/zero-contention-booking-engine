package serve

import (
	"bufio"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func newServer(t *testing.T, allow string) *httptest.Server {
	t.Helper()
	s, err := New(context.Background(), Config{Allow: []string{allow}, MaxRate: 1000, MaxDuration: 10 * time.Second,
		MaxStep: 5 * time.Second, Timeout: 2 * time.Second, MaxInFlight: 100})
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(s.Handler())
	t.Cleanup(srv.Close)
	return srv
}

func post(t *testing.T, base, body string) (*http.Response, map[string]string) {
	t.Helper()
	resp, err := http.Post(base+"/tests", "application/json", strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]string
	json.NewDecoder(resp.Body).Decode(&m)
	return resp, m
}

func TestNormalizeTarget(t *testing.T) {
	for in, want := range map[string]string{
		"http://Search-Node:8080/": "http://search-node:8080",
		"https://x.example/api//":  "https://x.example/api",
	} {
		if got, err := NormalizeTarget(in); err != nil || got != want {
			t.Errorf("%s: %q %v", in, got, err)
		}
	}
	for _, bad := range []string{"ftp://x", "search-node:8080", "http://u:p@x", "http://x/?q=1", ""} {
		if _, err := NormalizeTarget(bad); err == nil {
			t.Errorf("%q accepted", bad)
		}
	}
}

func TestRefusesTargetsOutsideTheAllowListAndCaps(t *testing.T) {
	srv := newServer(t, "http://search-node:8080")
	for body, code := range map[string]int{
		`{"target":"http://evil.example","rates":[10],"step_s":1}`:           http.StatusForbidden,
		`{"target":"http://search-node:8080","rates":[5000],"step_s":1}`:     http.StatusBadRequest, // rate cap
		`{"target":"http://search-node:8080","rates":[10,20,30],"step_s":5}`: http.StatusBadRequest, // duration cap
		`{"target":"http://search-node:8080","rates":[10],"step_s":60}`:      http.StatusBadRequest, // step cap
		`{"target":"http://search-node:8080","rates":[],"step_s":1}`:         http.StatusBadRequest,
		`{"target":"http://search-node:8080","rates":[10],"bogus":1}`:        http.StatusBadRequest,
	} {
		if resp, m := post(t, srv.URL, body); resp.StatusCode != code {
			t.Errorf("%s: %d %v, want %d", body, resp.StatusCode, m, code)
		}
	}
}

// End to end: a test against an allowed in-process node streams ticks, steps and the result.
func TestTestStreamsEventsAndResult(t *testing.T) {
	node := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !strings.HasPrefix(r.URL.Path, "/v2/hotel/available") {
			http.NotFound(w, r)
			return
		}
		w.Write([]byte(`{"hotels":[]}`))
	}))
	defer node.Close()
	srv := newServer(t, node.URL)

	resp, m := post(t, srv.URL, `{"target":"`+node.URL+`","rates":[20,40],"step_s":1,"destination":1}`)
	if resp.StatusCode != http.StatusCreated || m["id"] == "" {
		t.Fatalf("create: %d %v", resp.StatusCode, m)
	}
	if busy, _ := post(t, srv.URL, `{"target":"`+node.URL+`","rates":[20],"step_s":1}`); busy.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("second concurrent test: %d", busy.StatusCode)
	}

	ev, err := http.Get(srv.URL + m["events"])
	if err != nil {
		t.Fatal(err)
	}
	defer ev.Body.Close()
	if ct := ev.Header.Get("Content-Type"); ct != "text/event-stream" {
		t.Fatalf("content type %q", ct)
	}
	counts := map[string]int{}
	var last string
	sc := bufio.NewScanner(ev.Body)
	sc.Buffer(make([]byte, 1<<20), 1<<20)
	for sc.Scan() {
		line := sc.Text()
		if name, ok := strings.CutPrefix(line, "event: "); ok {
			counts[name]++
			last = name
		}
		if data, ok := strings.CutPrefix(line, "data: "); ok && last == "result" {
			var res struct {
				Steps []struct {
					Offered int  `json:"offered_rate"`
					OK      int  `json:"ok_2xx"`
					Sat     bool `json:"saturated"`
				} `json:"steps"`
				MaxSustained int `json:"max_sustained_rate"`
			}
			if err := json.Unmarshal([]byte(data), &res); err != nil {
				t.Fatal(err)
			}
			if len(res.Steps) != 2 || res.Steps[1].OK != 40 || res.MaxSustained != 40 {
				t.Fatalf("result %+v", res)
			}
		}
	}
	if counts["result"] != 1 || counts["step"] != 2 || counts["tick"] < 1 {
		t.Fatalf("events %v", counts)
	}

	// replay after the end, and GET /tests/{id}
	again, _ := http.Get(srv.URL + m["events"])
	b := new(strings.Builder)
	bufio.NewReader(again.Body).WriteTo(b)
	again.Body.Close()
	if !strings.Contains(b.String(), "event: result") {
		t.Fatal("no replay")
	}
	got, _ := http.Get(srv.URL + m["result"])
	var st struct {
		Done bool `json:"done"`
	}
	json.NewDecoder(got.Body).Decode(&st)
	got.Body.Close()
	if !st.Done {
		t.Fatal("not done")
	}
}

func TestStopEndsARunningTestOnlyWithItsKey(t *testing.T) {
	node := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte(`{"hotels":[]}`))
	}))
	defer node.Close()
	srv := newServer(t, node.URL)

	resp, m := post(t, srv.URL, `{"target":"`+node.URL+`","rates":[20,40],"step_s":5,"destination":1}`)
	if resp.StatusCode != http.StatusCreated || m["stop_key"] == "" {
		t.Fatalf("create: %d %v", resp.StatusCode, m)
	}

	// /config shows it as running, so a panel can disable Start and follow it
	var cfg struct {
		Running []struct {
			ID     string `json:"id"`
			Events string `json:"events"`
		} `json:"running"`
	}
	c, _ := http.Get(srv.URL + "/config")
	json.NewDecoder(c.Body).Decode(&cfg)
	c.Body.Close()
	if len(cfg.Running) != 1 || cfg.Running[0].ID != m["id"] {
		t.Fatalf("running %+v", cfg.Running)
	}

	stop := func(key string) int {
		req, _ := http.NewRequest(http.MethodPost, srv.URL+m["stop"], nil)
		if key != "" {
			req.Header.Set("X-Stop-Key", key)
		}
		r, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		r.Body.Close()
		return r.StatusCode
	}
	if code := stop("wrong"); code != http.StatusForbidden {
		t.Fatalf("stop with a wrong key: %d", code)
	}
	if code := stop(""); code != http.StatusForbidden {
		t.Fatalf("stop without a key: %d", code)
	}
	start := time.Now()
	if code := stop(m["stop_key"]); code != http.StatusAccepted {
		t.Fatalf("stop: %d", code)
	}

	ev, err := http.Get(srv.URL + m["events"])
	if err != nil {
		t.Fatal(err)
	}
	b := new(strings.Builder)
	bufio.NewReader(ev.Body).WriteTo(b)
	ev.Body.Close()
	if !strings.Contains(b.String(), "event: result") || !strings.Contains(b.String(), "stopped by whoever started it") {
		t.Fatalf("no stopped result: %s", b.String())
	}
	if d := time.Since(start); d > 3*time.Second {
		t.Fatalf("stop took %v (the ladder had 10 s left)", d)
	}
	c, _ = http.Get(srv.URL + "/config")
	cfg.Running = nil
	json.NewDecoder(c.Body).Decode(&cfg)
	c.Body.Close()
	if len(cfg.Running) != 0 {
		t.Fatalf("still running %+v", cfg.Running)
	}
}
