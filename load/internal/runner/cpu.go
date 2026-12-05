package runner

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"time"
)

// Node is what the node says about itself on its CPU endpoint (GET /v2/admin/cpu).
type Node struct {
	URL    string `json:"url"`
	CPUs   int    `json:"cpus"`
	Model  string `json:"cpu_model"`
	Engine string `json:"engine"`
}

type cpuAnswer struct {
	CPUNanos int64  `json:"cpuNanos"`
	CPUs     int    `json:"cpus"`
	Model    string `json:"cpuModel"`
	Engine   string `json:"engine"`
}

// fetchCPU reads the node's CPU time. A loaded node may shed it with a 503: a few retries.
func fetchCPU(ctx context.Context, client *http.Client, url string) (cpuAnswer, time.Time, error) {
	var last error
	for try := 0; try < 5 && ctx.Err() == nil; try++ {
		if try > 0 {
			sleepUntil(ctx, time.Now().Add(50*time.Millisecond))
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
		if err != nil {
			return cpuAnswer{}, time.Time{}, err
		}
		resp, err := client.Do(req)
		if err != nil {
			last = err
			continue
		}
		var a cpuAnswer
		err = json.NewDecoder(resp.Body).Decode(&a)
		resp.Body.Close()
		at := time.Now()
		switch {
		case resp.StatusCode != http.StatusOK:
			last = fmt.Errorf("status %d", resp.StatusCode)
		case err != nil:
			last = err
		case a.CPUs <= 0:
			return a, at, fmt.Errorf("not a CPU endpoint (no cpus)")
		case a.CPUNanos < 0:
			return a, at, fmt.Errorf("the node does not know its CPU time")
		default:
			return a, at, nil
		}
	}
	return cpuAnswer{}, time.Time{}, last
}

// nodeCPU fills a step's node CPU columns from readings at its start and end.
func nodeCPU(s *Step, c0, c1 cpuAnswer, t0, t1 time.Time) {
	cpu := float64(c1.CPUNanos-c0.CPUNanos) / 1e9
	wall := t1.Sub(t0).Seconds()
	if cpu <= 0 || wall <= 0 {
		return
	}
	s.NodeCPUSeconds = round3(cpu)
	s.NodeCores = round2(cpu / wall)
	s.ReqPerCPUSecond = round2(float64(s.OK) / cpu)
}
