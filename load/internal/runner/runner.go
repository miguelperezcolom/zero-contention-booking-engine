// Package runner runs a constant-rate ladder against an HTTP target until it saturates.
package runner

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"runtime"
	"sort"
	"strconv"
	"sync"
	"time"

	"zcbe-load/internal/hist"
)

// Config of a run. Requests are absolute URLs, sent in order and cycled.
type Config struct {
	Target      string
	Requests    []string
	RequestSet  string // description of the request set, for the result
	Rates       []int
	Step        time.Duration
	Warmup      time.Duration // at the first rate, before the ladder; not recorded
	Timeout     time.Duration
	MaxInFlight int
	Criteria    Criteria
	RTTURL      string // light endpoint for the baseline; falls back to Requests[0]
	RTTSamples  int
	CPUURL      string // the node's CPU endpoint (GET /v2/admin/cpu); "" or no answer: no CPU columns
	Label       string // where the generator runs, e.g. "Hetzner fsn1, same VLAN"
	Client      *http.Client
	OnTick      func(Tick) // once per second, if set
	OnStep      func(Step) // after each step, if set
}

// Defaults fills the zero fields.
func (c *Config) Defaults() {
	if c.Step == 0 {
		c.Step = 10 * time.Second
	}
	if c.Timeout == 0 {
		c.Timeout = 5 * time.Second
	}
	if c.MaxInFlight == 0 {
		c.MaxInFlight = 10_000
	}
	if c.RTTSamples == 0 {
		c.RTTSamples = 5
	}
	if c.Criteria.MinAchieved == 0 {
		c.Criteria.MinAchieved = 0.95
	}
	if c.Client == nil {
		c.Client = NewClient(c.MaxInFlight, c.Timeout)
	}
}

// NewClient is a keep-alive client sized for maxInFlight concurrent requests.
func NewClient(maxInFlight int, timeout time.Duration) *http.Client {
	tr := &http.Transport{
		Proxy:               nil,
		DialContext:         (&net.Dialer{Timeout: timeout, KeepAlive: 30 * time.Second}).DialContext,
		MaxIdleConns:        maxInFlight,
		MaxIdleConnsPerHost: maxInFlight,
		IdleConnTimeout:     90 * time.Second,
		DisableCompression:  true, // measure the bytes the node sends, no client-side gunzip
	}
	return &http.Client{Transport: tr, Timeout: timeout}
}

// Run measures the RTT baseline, then runs each rate for cfg.Step until a step saturates or ctx
// is cancelled. The result holds every completed step.
func Run(ctx context.Context, cfg Config) (*Result, error) {
	cfg.Defaults()
	if len(cfg.Requests) == 0 || len(cfg.Rates) == 0 {
		return nil, errors.New("no requests or no rates")
	}
	for _, r := range cfg.Rates {
		if r <= 0 {
			return nil, fmt.Errorf("rate %d must be > 0", r)
		}
	}
	res := &Result{
		Tool:       "zcbe-load",
		Machine:    thisMachine(cfg.Label),
		Target:     cfg.Target,
		RequestSet: cfg.RequestSet,
		Requests:   len(cfg.Requests),
		Start:      time.Now().UTC(),
		StepS:      cfg.Step.Seconds(),
		TimeoutMs:  ms(cfg.Timeout),
		Criteria:   cfg.Criteria,
	}
	res.RTT = measureRTT(ctx, cfg)

	r := &run{cfg: cfg, t0: time.Now()}
	if cfg.CPUURL != "" {
		if a, _, err := fetchCPU(ctx, cfg.Client, cfg.CPUURL); err == nil {
			res.Node = &Node{URL: cfg.CPUURL, CPUs: a.CPUs, Model: a.Model, Engine: a.Engine}
			r.cpuURL = cfg.CPUURL
		}
	}
	if cfg.Warmup > 0 {
		r.step(ctx, -1, cfg.Rates[0], cfg.Warmup)
	}
	stopTicks := r.startTicks()
	defer stopTicks()
	for i, rate := range cfg.Rates {
		if ctx.Err() != nil {
			res.StopReason = "cancelled"
			break
		}
		s := r.step(ctx, i, rate, cfg.Step)
		s.Saturated, s.Reason = cfg.Criteria.Saturated(s)
		res.Steps = append(res.Steps, s)
		if cfg.OnStep != nil {
			cfg.OnStep(s)
		}
		if s.Saturated {
			res.SaturatedAt = rate
			res.StopReason = s.Reason
			break
		}
		res.MaxSustainedRate = rate
		res.MaxSustainedServed = s.ServedRate
	}
	if res.StopReason == "" {
		res.StopReason = "ladder finished without saturation"
	}
	res.DurationS = time.Since(r.t0).Seconds()
	return res, nil
}

// run is the state shared by the steps of one run.
type run struct {
	cfg    Config
	t0     time.Time
	cpuURL string // set when the node answered its CPU endpoint
	next   int    // next request of cfg.Requests

	mu     sync.Mutex
	window *acc // current second, for ticks
	cur    *acc // current step
	curIdx int
	curOff int
}

// acc accumulates the outcome of requests.
type acc struct {
	all, ok, lag    *hist.H
	sent            int64
	ok2xx, s503     int64
	other, timeouts int64
	errs            int64
	bytes           int64
	status          map[int]int64
	lastDone        time.Time
	errSample       string
}

func newAcc() *acc {
	return &acc{all: hist.New(), ok: hist.New(), lag: hist.New(), status: map[int]int64{}}
}

type outcome struct {
	latency, lag time.Duration
	status       int // 0 when no response
	timeout      bool
	err          error
	bytes        int64
	done         time.Time
}

func (a *acc) add(o outcome) {
	a.all.RecordDuration(o.latency)
	switch {
	case o.timeout:
		a.timeouts++
	case o.err != nil:
		a.errs++
		if a.errSample == "" {
			a.errSample = o.err.Error()
		}
	case o.status >= 200 && o.status < 300:
		a.ok2xx++
		a.ok.RecordDuration(o.latency)
	case o.status == http.StatusServiceUnavailable:
		a.s503++
	default:
		a.other++
	}
	if o.status != 0 {
		a.status[o.status]++
		a.bytes += o.bytes
	}
	if o.done.After(a.lastDone) {
		a.lastDone = o.done
	}
}

func (a *acc) completed() int64 { return a.ok2xx + a.s503 + a.other + a.timeouts + a.errs }

// step sends rate × d requests on the open-model schedule, waits for the stragglers (bounded by the
// timeout) and summarises them. idx < 0 is the warm-up.
func (r *run) step(ctx context.Context, idx, rate int, d time.Duration) Step {
	a := newAcc()
	r.mu.Lock()
	r.cur, r.curIdx, r.curOff = a, idx, rate
	r.mu.Unlock()

	var c0 cpuAnswer
	var ct0 time.Time
	cpuOK := false
	if idx >= 0 && r.cpuURL != "" {
		var err error
		c0, ct0, err = fetchCPU(ctx, r.cfg.Client, r.cpuURL)
		cpuOK = err == nil
	}
	total := Total(rate, d)
	sem := make(chan struct{}, r.cfg.MaxInFlight)
	var wg sync.WaitGroup
	start := time.Now()
	var sent int64
	for sent < total && ctx.Err() == nil {
		due := Due(time.Since(start), rate, total)
		for ; sent < due; sent++ {
			intended := start.Add(Offset(sent, rate))
			sem <- struct{}{} // at MaxInFlight the send waits; the wait counts in its latency
			url := r.cfg.Requests[r.next]
			r.next = (r.next + 1) % len(r.cfg.Requests)
			wg.Add(1)
			go func() {
				defer func() { <-sem; wg.Done() }()
				r.record(a, r.do(ctx, url, intended))
			}()
		}
		if sent < total {
			sleepUntil(ctx, start.Add(Offset(sent, rate)))
		}
	}
	sendEnd := time.Now()
	wg.Wait()

	a.sent = sent
	s := summarize(a, rate, d, start, sendEnd)
	s.Index = idx
	if cpuOK {
		if c1, ct1, err := fetchCPU(ctx, r.cfg.Client, r.cpuURL); err == nil {
			nodeCPU(&s, c0, c1, ct0, ct1)
		}
	}
	return s
}

func sleepUntil(ctx context.Context, t time.Time) {
	d := time.Until(t)
	if d <= 0 {
		return
	}
	tm := time.NewTimer(d)
	defer tm.Stop()
	select {
	case <-tm.C:
	case <-ctx.Done():
	}
}

func (r *run) do(ctx context.Context, url string, intended time.Time) outcome {
	sendAt := time.Now()
	o := outcome{lag: sendAt.Sub(intended)}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err == nil {
		var resp *http.Response
		resp, err = r.cfg.Client.Do(req)
		if err == nil {
			o.bytes, err = io.Copy(io.Discard, resp.Body)
			resp.Body.Close()
			o.status = resp.StatusCode
		}
	}
	o.done = time.Now()
	o.latency = o.done.Sub(intended)
	if err != nil {
		var ne net.Error
		if errors.Is(err, context.DeadlineExceeded) || (errors.As(err, &ne) && ne.Timeout()) {
			o.timeout = true
		} else {
			o.err = err
		}
		o.status = 0
	}
	return o
}

func (r *run) record(a *acc, o outcome) {
	r.mu.Lock()
	a.add(o)
	a.lag.RecordDuration(o.lag)
	if r.window != nil && a == r.cur {
		r.window.add(o)
	}
	r.mu.Unlock()
}

// startTicks emits one Tick per second (by completion time) while the ladder runs.
func (r *run) startTicks() (stop func()) {
	if r.cfg.OnTick == nil {
		return func() {}
	}
	r.mu.Lock()
	r.window = newAcc()
	r.mu.Unlock()
	done := make(chan struct{})
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		tk := time.NewTicker(time.Second)
		defer tk.Stop()
		begin := time.Now()
		for {
			select {
			case <-done:
				return
			case now := <-tk.C:
				r.mu.Lock()
				w, idx, off := r.window, r.curIdx, r.curOff
				r.window = newAcc()
				r.mu.Unlock()
				r.cfg.OnTick(tickOf(w, int(now.Sub(begin).Round(time.Second)/time.Second), idx, off))
			}
		}
	}()
	return func() { close(done); wg.Wait() }
}

func tickOf(w *acc, t, idx, offered int) Tick {
	n := w.completed()
	tk := Tick{Type: "tick", T: t, Step: idx, Offered: offered, Responses: n, OK: w.ok2xx,
		S503: w.s503, Other: w.other + w.errs, Timeouts: w.timeouts,
		P50Ms: ms(time.Duration(w.all.Quantile(0.5))), P99Ms: ms(time.Duration(w.all.Quantile(0.99)))}
	if n > 0 {
		tk.ErrorsPct = round2(100 * float64(n-w.ok2xx) / float64(n))
	}
	return tk
}

func summarize(a *acc, rate int, d time.Duration, start, sendEnd time.Time) Step {
	s := Step{
		Offered: rate, Sent: a.sent, OK: a.ok2xx, S503: a.s503, OtherStatus: a.other,
		Timeouts: a.timeouts, Errors: a.errs, ErrorSample: a.errSample,
		Latency: latencyOf(a.all), OKLatency: latencyOf(a.ok),
		SendLagP99Ms: ms(time.Duration(a.lag.Quantile(0.99))), SendLagMaxMs: ms(time.Duration(a.lag.Max())),
		Status: map[string]int64{},
	}
	// rates over the nominal step duration, or longer when sending or answering ran late
	sendD := max(d, sendEnd.Sub(start))
	s.DurationS = round2(sendD.Seconds())
	if sendD > 0 {
		s.SentRate = round2(float64(a.sent) / sendD.Seconds())
	}
	// served/s = 2xx / (first send .. last response): vegeta's throughput, the journal's "served/s"
	if span := max(d, a.lastDone.Sub(start)); a.ok2xx > 0 && span > 0 {
		s.ServedRate = round2(float64(a.ok2xx) / span.Seconds())
	}
	if n := a.completed(); n > 0 {
		s.ErrorsPct = round2(100 * float64(n-a.ok2xx) / float64(n))
	}
	if responses := a.ok2xx + a.s503 + a.other; responses > 0 {
		s.BytesPerResponse = a.bytes / responses
	}
	codes := make([]int, 0, len(a.status))
	for c := range a.status {
		codes = append(codes, c)
	}
	sort.Ints(codes)
	for _, c := range codes {
		s.Status[strconv.Itoa(c)] = a.status[c]
	}
	return s
}

func latencyOf(h *hist.H) Latency {
	q := func(p float64) float64 { return ms(time.Duration(h.Quantile(p))) }
	return Latency{Count: int64(h.Count()), P50: q(0.5), P90: q(0.9), P99: q(0.99), P999: q(0.999),
		Max: ms(time.Duration(h.Max())), Mean: round3(h.Mean() / 1e6)}
}

// measureRTT sends a few sequential requests to a light endpoint (after one unrecorded request to
// open the connection) and keeps their latency apart from the ladder.
func measureRTT(ctx context.Context, cfg Config) RTT {
	url, fallback := cfg.RTTURL, false
	try := func(u string) (time.Duration, int, error) {
		t := time.Now()
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
		if err != nil {
			return 0, 0, err
		}
		resp, err := cfg.Client.Do(req)
		if err != nil {
			return 0, 0, err
		}
		io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		return time.Since(t), resp.StatusCode, nil
	}
	if url != "" {
		if _, code, err := try(url); err != nil || code < 200 || code >= 300 {
			url = ""
		}
	}
	if url == "" {
		url, fallback = cfg.Requests[0], cfg.RTTURL != ""
		try(url) // open the connection
	}
	h := hist.New()
	rtt := RTT{URL: url, Fallback: fallback}
	for i := 0; i < cfg.RTTSamples; i++ {
		d, _, err := try(url)
		if err != nil {
			rtt.Error = err.Error()
			break
		}
		h.RecordDuration(d)
	}
	rtt.Samples = int(h.Count())
	rtt.MinMs, rtt.MedianMs, rtt.MaxMs = ms(time.Duration(h.Min())), ms(time.Duration(h.Quantile(0.5))), ms(time.Duration(h.Max()))
	return rtt
}

func thisMachine(label string) Machine {
	host, _ := os.Hostname()
	return Machine{Hostname: host, OS: runtime.GOOS, Arch: runtime.GOARCH, CPUs: runtime.NumCPU(),
		Go: runtime.Version(), Label: label}
}

func ms(d time.Duration) float64 { return round3(float64(d) / 1e6) }

func round2(f float64) float64 { return float64(int64(f*100+0.5)) / 100 }
func round3(f float64) float64 { return float64(int64(f*1000+0.5)) / 1000 }
