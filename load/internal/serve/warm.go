package serve

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"sync"
	"time"

	"zcbe-load/internal/mix"
	"zcbe-load/internal/runner"
)

// WarmUp loads every allow-listed target, unrecorded, before the service accepts tests: a node
// that has just started (a JVM above all) answers its first seconds of load with its JIT still
// compiling, and a test run then would measure the warm-up, not the engine. Each target is waited
// for (GET /health) up to wait, then given a short ladder over destinations 1-4 lasting about d.
// Tests are refused (429, Retry-After) until every target is done. It returns at once (the flag is
// set before it returns, so call it before serving): the warm-up runs in the background.
func (s *Server) WarmUp(ctx context.Context, d, wait time.Duration) {
	if d <= 0 || len(s.allow) == 0 {
		return
	}
	s.mu.Lock()
	s.warming = true
	s.mu.Unlock()
	go s.warmUp(ctx, d, wait)
}

func (s *Server) warmUp(ctx context.Context, d, wait time.Duration) {
	defer func() {
		s.mu.Lock()
		s.warming = false
		s.mu.Unlock()
	}()
	var paths []string
	per := [][]string{mix.Paths(1, 400), mix.Paths(2, 400), mix.Paths(3, 400), mix.Paths(4, 400)}
	for i := 0; i < 400; i++ { // interleaved: every destination size from the first second
		for _, p := range per {
			if i < len(p) {
				paths = append(paths, p[i])
			}
		}
	}
	var wg sync.WaitGroup
	for target := range s.allow {
		wg.Add(1)
		go func() {
			defer wg.Done()
			t0 := time.Now()
			if !waitHealthy(ctx, target+"/health", wait) {
				log.Printf("warm-up: %s not healthy after %v, skipped", target, wait)
				return
			}
			reqs := make([]string, len(paths))
			for i, p := range paths {
				reqs[i] = target + p
			}
			step := d / 3
			if step < time.Second {
				step = time.Second
			}
			_, err := runner.Run(ctx, runner.Config{Target: target, Requests: reqs, Rates: []int{100, 250, 500}, Step: step,
				RequestSet: "warm-up", Timeout: s.cfg.Timeout, MaxInFlight: 2000, RTTURL: target + "/health",
				Criteria: runner.Criteria{MinAchieved: 1e-9, MaxErrorsPct: 100}}) // never saturated, never stops early: only warming
			log.Printf("warm-up: %s done in %v (err %v)", target, time.Since(t0).Round(time.Second), err)
		}()
	}
	wg.Wait()
}

func waitHealthy(ctx context.Context, url string, wait time.Duration) bool {
	client := &http.Client{Timeout: 2 * time.Second}
	end := time.Now().Add(wait)
	for time.Now().Before(end) {
		if rs, err := client.Get(url); err == nil {
			io.Copy(io.Discard, rs.Body)
			rs.Body.Close()
			if rs.StatusCode == http.StatusOK {
				return true
			}
		}
		select {
		case <-ctx.Done():
			return false
		case <-time.After(3 * time.Second):
		}
	}
	return false
}

// Sink hands finished results and audit lines to the gate (zcbe-load gate), which keeps them on its
// volume: the machine that runs the tests is switched off when idle, and the result links must
// still work then.
type Sink struct {
	base   string
	client *http.Client
	lines  chan []byte
}

// NewSink posts to base (the gate's internal listener, e.g. http://zcbe-load-gate:8091).
func NewSink(base string) *Sink {
	k := &Sink{base: base, client: &http.Client{Timeout: 10 * time.Second}, lines: make(chan []byte, 1024)}
	go func() {
		for line := range k.lines {
			k.post("/internal/audit", line)
		}
	}()
	return k
}

// Write queues one audit line (Audit writes whole lines); never blocks the API.
func (k *Sink) Write(p []byte) (int, error) {
	select {
	case k.lines <- bytes.Clone(p):
	default:
		log.Printf("sink: audit queue full, line dropped")
	}
	return len(p), nil
}

// SaveResult posts a finished result, retrying for about a minute.
func (k *Sink) SaveResult(rec *Record) error {
	b, err := json.Marshal(rec)
	if err != nil {
		return err
	}
	for attempt := 0; ; attempt++ {
		if err = k.post("/internal/results", b); err == nil || attempt == 5 {
			return err
		}
		time.Sleep(time.Duration(attempt+1) * 3 * time.Second)
	}
}

func (k *Sink) post(path string, body []byte) error {
	rs, err := k.client.Post(k.base+path, "application/json", bytes.NewReader(body))
	if err != nil {
		log.Printf("sink %s: %v", path, err)
		return err
	}
	io.Copy(io.Discard, rs.Body)
	rs.Body.Close()
	if rs.StatusCode/100 != 2 {
		log.Printf("sink %s: HTTP %d", path, rs.StatusCode)
		return fmt.Errorf("sink %s: HTTP %d", path, rs.StatusCode)
	}
	return nil
}
