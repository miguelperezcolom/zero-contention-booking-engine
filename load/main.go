// Command zcbe-load stresses a booking engine's GET /v2/hotel/available with a constant-rate ladder
// until it saturates (open model, latency from the intended start, log-linear histograms).
//
//	zcbe-load run --target http://localhost:8080 [--rates 500,1000,2000] [--step 10s] [--live]
//	zcbe-load serve --listen :8090 --allow-target http://search-node:8080
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/signal"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"zcbe-load/internal/gate"
	"zcbe-load/internal/mix"
	"zcbe-load/internal/runner"
	"zcbe-load/internal/serve"
)

const usage = `zcbe-load: constant-rate load ladder for GET /v2/hotel/available

  zcbe-load run   --target URL [flags]   run a ladder from this machine, print a table, write JSON
  zcbe-load serve --allow-target URL     hosted mode: POST /tests, GET /tests/{id}/events (SSE), GET /results/{id}
  zcbe-load gate  --backend URL          always-on front of a load machine switched off when idle (Kubernetes)

Run "zcbe-load run -h" or "zcbe-load serve -h" for the flags.
`

func main() {
	if len(os.Args) < 2 {
		fmt.Fprint(os.Stderr, usage)
		os.Exit(2)
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	var err error
	switch os.Args[1] {
	case "run":
		err = cmdRun(ctx, os.Args[2:])
	case "serve":
		err = cmdServe(ctx, os.Args[2:])
	case "gate":
		err = cmdGate(ctx, os.Args[2:])
	case "-h", "--help", "help":
		fmt.Print(usage)
	default:
		fmt.Fprint(os.Stderr, usage)
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "zcbe-load:", err)
		os.Exit(1)
	}
}

func cmdRun(ctx context.Context, args []string) error {
	fs := flag.NewFlagSet("run", flag.ExitOnError)
	target := fs.String("target", "", "base URL of the node, e.g. http://localhost:8080 (required)")
	rates := fs.String("rates", "500,1000,2000,4000,6000,8000,10000,12000,14000,16000,20000", "offered rates (req/s), comma-separated, ascending")
	step := fs.Duration("step", 10*time.Second, "duration of each rate")
	warmup := fs.Duration("warmup", 0, "warm-up at the first rate before the ladder (not recorded)")
	maxErr := fs.Float64("max-errors-pct", 1, "a step with more non-2xx responses than this % is saturated")
	minAch := fs.Float64("min-achieved", 0.95, "a step serving (2xx/s) less than this fraction of the offered rate is saturated")
	maxP99 := fs.Duration("max-p99", 0, "a step with a p99 above this is saturated (0: no limit)")
	dest := fs.Int("destination", 1, "request set: the benchmark mix of this destination id (its size depends on the node's catalog: with -Dzcbe.hotels=10,100,1000, 1 = 100 hotels and 2 = 1000)")
	n := fs.Int("requests", 5000, "distinct requests generated for --destination")
	mixFile := fs.String("mix", "", "request file instead of --destination: \"GET <url>\" (vegeta targets) or bare URLs/paths, one per line")
	timeout := fs.Duration("timeout", 5*time.Second, "per-request timeout")
	inflight := fs.Int("max-inflight", 10000, "concurrent requests (connections) at most")
	rttPath := fs.String("rtt-path", "/health", "light endpoint for the RTT baseline (falls back to a search)")
	cpuPath := fs.String("cpu-path", "/v2/admin/cpu", "the node's CPU endpoint, read per step for its cores busy and requests per CPU-second (\"\": off)")
	label := fs.String("label", "", "where the generator runs, stored in the result (e.g. \"Hetzner fsn1, same VLAN\")")
	out := fs.String("out", "", "write the result JSON to this file")
	live := fs.Bool("live", false, "print one JSON line per second (and per step) on stdout")
	fs.Parse(args)

	if *target == "" {
		fs.Usage()
		return errors.New("--target is required")
	}
	base, err := serve.NormalizeTarget(*target)
	if err != nil {
		return fmt.Errorf("--target: %w", err)
	}
	ladder, err := parseRates(*rates)
	if err != nil {
		return err
	}
	var reqs []string
	var set string
	if *mixFile != "" {
		f, err := os.Open(*mixFile)
		if err != nil {
			return err
		}
		reqs, err = mix.ReadFile(f)
		f.Close()
		if err != nil {
			return fmt.Errorf("%s: %w", *mixFile, err)
		}
		set = "file " + *mixFile
	} else {
		reqs = mix.Paths(*dest, *n)
		set = fmt.Sprintf("destination %d, benchmark mix", *dest)
	}
	for i, r := range reqs {
		if strings.HasPrefix(r, "/") {
			reqs[i] = base + r
		}
	}

	var outMu sync.Mutex
	emit := func(v any) {
		b, _ := json.Marshal(v)
		outMu.Lock()
		os.Stdout.Write(append(b, '\n'))
		outMu.Unlock()
	}
	cfg := runner.Config{
		Target: base, Requests: reqs, RequestSet: set, Rates: ladder, Step: *step, Warmup: *warmup,
		Timeout: *timeout, MaxInFlight: *inflight, Label: *label,
		Criteria: runner.Criteria{MinAchieved: *minAch, MaxErrorsPct: *maxErr, MaxP99Ms: float64(*maxP99) / 1e6},
		OnStep: func(s runner.Step) {
			if *live {
				emit(struct {
					Type string `json:"type"`
					runner.Step
				}{"step", s})
			} else {
				fmt.Fprintf(os.Stderr, "%6d/s: served %.0f/s, errors %.2f %%, p50 %.2f ms, p99 %.2f ms%s\n",
					s.Offered, s.ServedRate, s.ErrorsPct, s.Latency.P50, s.Latency.P99, map[bool]string{true: "  saturated: " + s.Reason}[s.Saturated])
			}
		},
	}
	if *rttPath != "" {
		cfg.RTTURL = base + *rttPath
	}
	if *cpuPath != "" {
		cfg.CPUURL = base + *cpuPath
	}
	if *live {
		cfg.OnTick = func(t runner.Tick) { emit(t) }
	}
	res, err := runner.Run(ctx, cfg)
	if err != nil {
		return err
	}
	if *live {
		fmt.Println()
	}
	res.Markdown(os.Stdout)
	if *out != "" {
		b, _ := json.MarshalIndent(res, "", "  ")
		if err := os.WriteFile(*out, append(b, '\n'), 0o644); err != nil {
			return err
		}
		fmt.Fprintln(os.Stderr, "result written to", *out)
	}
	return nil
}

func parseRates(s string) ([]int, error) {
	var out []int
	for _, f := range strings.Split(s, ",") {
		r, err := strconv.Atoi(strings.TrimSpace(f))
		if err != nil || r <= 0 {
			return nil, fmt.Errorf("--rates: %q is not a positive integer", f)
		}
		if len(out) > 0 && r <= out[len(out)-1] {
			return nil, fmt.Errorf("--rates must be ascending (%d after %d)", r, out[len(out)-1])
		}
		out = append(out, r)
	}
	return out, nil
}

func cmdServe(ctx context.Context, args []string) error {
	fs := flag.NewFlagSet("serve", flag.ExitOnError)
	listen := fs.String("listen", ":8090", "listen address")
	allow := fs.String("allow-target", "", "comma-separated base URLs that may be loaded without a proof (our own nodes)")
	maxRate := fs.Int("max-rate", 20000, "highest rate a test may offer (req/s)")
	maxDur := fs.Duration("max-duration", 3*time.Minute, "longest ladder (steps × step)")
	maxStep := fs.Duration("max-step", 30*time.Second, "longest step")
	concurrent := fs.Int("max-concurrent", 1, "tests running at the same time")
	timeout := fs.Duration("timeout", 5*time.Second, "per-request timeout")
	inflight := fs.Int("max-inflight", 10000, "concurrent requests per test at most")
	label := fs.String("label", "", "where the service runs, stored in each result (e.g. \"Hetzner fsn1 (Cloudfleet)\")")
	acceptProven := fs.Bool("accept-proven-targets", false, "also load targets outside the allow-list that prove ownership (token at /.well-known/zcbe-challenge or DNS TXT _zcbe-challenge.<host>); off: allow-list only")
	allowPrivate := fs.Bool("allow-private-targets", false, "let proven targets be private/loopback addresses (local testing only; never on a public service)")
	secretFile := fs.String("secret-file", "", "key of the challenge tokens, created if missing (\"\": random, tokens change on restart)")
	cooldown := fs.Duration("cooldown", time.Minute, "after a test ends, its target's origin cannot be loaded again for this long")
	resultsDir := fs.String("results-dir", "", "persist finished results as <id>.json here, served at GET /results/{id} (\"\": memory only)")
	auditLog := fs.String("audit-log", "-", "audit log, JSON lines (\"-\": stderr, \"\": off)")
	corsOrigins := fs.String("cors-origin", "", "comma-separated browser origins allowed to call the API (e.g. http://localhost:4321; \"*\": any)")
	warmup := fs.Duration("warmup", 0, "load every allowed target this long, unrecorded, before accepting tests (0: off)")
	warmupWait := fs.Duration("warmup-wait", 10*time.Minute, "how long to wait for a target's /health before its warm-up")
	sinkURL := fs.String("sink", "", "the gate's internal URL (zcbe-load gate): finished results and audit lines are also posted there")
	fs.Parse(args)

	targets := splitList(*allow)
	secret, err := serve.LoadSecret(*secretFile)
	if err != nil {
		return err
	}
	var sink *serve.Sink
	var auditOut []io.Writer
	if *sinkURL != "" {
		sink = serve.NewSink(strings.TrimRight(*sinkURL, "/"))
		auditOut = append(auditOut, sink)
	}
	switch *auditLog {
	case "":
	case "-":
		auditOut = append(auditOut, os.Stderr)
	default:
		f, err := os.OpenFile(*auditLog, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o640)
		if err != nil {
			return err
		}
		defer f.Close()
		auditOut = append(auditOut, f)
	}
	var audit *serve.Audit
	if len(auditOut) > 0 {
		audit = serve.NewAudit(io.MultiWriter(auditOut...))
	}
	s, err := serve.New(ctx, serve.Config{Allow: targets, MaxRate: *maxRate, MaxDuration: *maxDur, MaxStep: *maxStep,
		MaxConcurrent: *concurrent, Timeout: *timeout, MaxInFlight: *inflight, Label: *label,
		AcceptProven: *acceptProven, AllowPrivate: *allowPrivate, Secret: secret, Cooldown: *cooldown,
		ResultsDir: *resultsDir, Audit: audit, CORSOrigins: splitList(*corsOrigins), Sink: sink})
	if err != nil {
		return err
	}
	s.WarmUp(ctx, *warmup, *warmupWait)
	srv := &http.Server{Addr: *listen, Handler: s.Handler(), ReadHeaderTimeout: 10 * time.Second}
	go func() {
		<-ctx.Done()
		sctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		srv.Shutdown(sctx)
	}()
	log.Printf("zcbe-load serve on %s, allowed targets %v, proven targets %v (no login: keep it inside the cluster)", *listen, targets, *acceptProven)
	if err := srv.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

func cmdGate(ctx context.Context, args []string) error {
	fs := flag.NewFlagSet("gate", flag.ExitOnError)
	listen := fs.String("listen", ":8090", "public listen address (behind the ingress)")
	internal := fs.String("internal-listen", ":8091", "listen address for the generator only (results and audit lines); never expose it")
	backend := fs.String("backend", "", "the generator's base URL (zcbe-load serve), e.g. http://zcbe-load (required)")
	generator := fs.String("generator", "zcbe-load", "the generator's deployment")
	deployments := fs.String("deployments", "zcbe-load", "comma-separated deployments of the machine (generator and targets), scaled together")
	namespace := fs.String("namespace", "", "their namespace (\"\": the gate's own)")
	idle := fs.Duration("idle", 20*time.Minute, "switch the machine off after this long without a test")
	poll := fs.Duration("poll", 10*time.Second, "state refresh")
	resultsDir := fs.String("results-dir", "", "results kept here, served at GET /results/{id} (required)")
	auditLog := fs.String("audit-log", "", "audit log, JSON lines (\"\": stderr)")
	corsOrigins := fs.String("cors-origin", "", "comma-separated browser origins allowed to call the API")
	fs.Parse(args)
	if *backend == "" || *resultsDir == "" {
		return errors.New("gate needs --backend and --results-dir")
	}
	if err := os.MkdirAll(*resultsDir, 0o755); err != nil {
		return err
	}
	var audit io.Writer = os.Stderr
	if *auditLog != "" {
		f, err := os.OpenFile(*auditLog, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o640)
		if err != nil {
			return err
		}
		defer f.Close()
		audit = f
	}
	kube, err := gate.InCluster(*namespace)
	if err != nil {
		return err
	}
	deps := splitList(*deployments)
	if !slices.Contains(deps, *generator) {
		deps = append(deps, *generator)
	}
	g, err := gate.New(gate.Config{Backend: *backend, Generator: *generator, Deployments: deps, Idle: *idle, Poll: *poll,
		Scaler: kube, Results: serve.NewResults(*resultsDir), Audit: audit, CORSOrigins: splitList(*corsOrigins)})
	if err != nil {
		return err
	}
	go g.Run(ctx)
	pub := &http.Server{Addr: *listen, Handler: g.Handler(), ReadHeaderTimeout: 10 * time.Second}
	in := &http.Server{Addr: *internal, Handler: g.InternalHandler(), ReadHeaderTimeout: 10 * time.Second}
	go func() {
		<-ctx.Done()
		sctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		pub.Shutdown(sctx)
		in.Shutdown(sctx)
	}()
	go func() {
		if err := in.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
			log.Fatalf("internal listener: %v", err)
		}
	}()
	log.Printf("zcbe-load gate on %s (internal %s): backend %s, deployments %v in %s, off after %v idle",
		*listen, *internal, *backend, deps, kube.Namespace, *idle)
	if err := pub.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

func splitList(s string) []string {
	var out []string
	for _, a := range strings.Split(s, ",") {
		if a = strings.TrimSpace(a); a != "" {
			out = append(out, a)
		}
	}
	return out
}
