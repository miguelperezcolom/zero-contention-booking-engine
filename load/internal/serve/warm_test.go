package serve

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"
)

func TestWarmUpLoadsTheTargetsAndRefusesTestsUntilDone(t *testing.T) {
	var searches atomic.Int64
	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/v2/hotel/available" {
			searches.Add(1)
		}
		w.Write([]byte(`{}`))
	}))
	defer target.Close()
	s, err := New(context.Background(), Config{Allow: []string{target.URL}, MaxRate: 1000, MaxDuration: 10 * time.Second,
		MaxStep: 5 * time.Second, Timeout: 2 * time.Second, MaxInFlight: 100})
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(s.Handler())
	defer srv.Close()
	config := func() map[string]any {
		rs, err := http.Get(srv.URL + "/config")
		if err != nil {
			t.Fatal(err)
		}
		defer rs.Body.Close()
		var m map[string]any
		json.NewDecoder(rs.Body).Decode(&m)
		return m
	}

	s.WarmUp(context.Background(), 3*time.Second, 10*time.Second)
	if config()["warming"] != true {
		t.Fatal("not warming right after WarmUp returned")
	}
	body := `{"target":"` + target.URL + `","rates":[10],"step_s":1}`
	if rs, m := post(t, srv.URL, body); rs.StatusCode != http.StatusTooManyRequests || rs.Header.Get("Retry-After") == "" {
		t.Fatalf("test while warming: %d %v", rs.StatusCode, m)
	}
	end := time.Now().Add(15 * time.Second)
	for config()["warming"] == true {
		if time.Now().After(end) {
			t.Fatal("warm-up never ended")
		}
		time.Sleep(200 * time.Millisecond)
	}
	if n := searches.Load(); n < 500 { // 100, 250, 500 req/s for 1 s each
		t.Fatalf("warm-up sent %d searches", n)
	}
	if rs, m := post(t, srv.URL, body); rs.StatusCode != http.StatusCreated {
		t.Fatalf("test after the warm-up: %d %v", rs.StatusCode, m)
	}
}
