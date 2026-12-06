# zcbe-load: load ladder for booking engines

Load generator of the load suite (`docs/design/load-suite.md`). It sends the benchmark searches to
`GET /v2/hotel/available` at a constant rate, step by step, until the target saturates, and reports
served searches/s and latency percentiles per step. It measures our own nodes (Java `search-node`,
the Go, Rust and C ports) over HTTP. Later it will measure any engine that speaks the same API.

Go module with no third-party dependencies (Go 1.23).

## Use

```sh
cd load
go build -o zcbe-load .

# ladder against a node on this machine, 10 s per rate, destination 1
# (100 hotels if the node runs with -Dzcbe.hotels=10,100,1000; see "Request set" below)
./zcbe-load run --target http://localhost:8080 --rates 2000,4000,6000,8000,12000 --step 10s --out result.json

# destination 2 (1000 hotels with -Dzcbe.hotels=10,100,1000), one JSON line per second, a p99 limit
./zcbe-load run --target http://localhost:8080 --destination 2 --rates 500,1000,1500 --max-p99 50ms --live

# vegeta target files work as the request set ("GET <url>" or bare URLs/paths, one per line)
./zcbe-load run --target http://localhost:8080 --mix d100.txt

# Docker (static binary on distroless)
docker build -t zcbe-load .
docker run --rm --network host zcbe-load run --target http://localhost:8080 --rates 500,1000
```

`run` flags: `--rates` (ascending req/s), `--step` (time per rate), `--warmup` (at the first rate, not
recorded), `--max-errors-pct` (default 1), `--min-achieved` (default 0.95), `--max-p99` (default
none), `--destination` / `--requests` or `--mix`, `--timeout` (5 s), `--max-inflight` (10,000),
`--rtt-path` (`/health`), `--label` (where the generator runs; it goes into the result), `--out`,
`--live`. Ctrl-C stops the ladder and still prints what was measured.

Output: one line per step on stderr while it runs (with `--live`, JSON lines on stdout instead),
then a markdown table on stdout, and the full result as JSON with `--out`:

```
zcbe-load → http://127.0.0.1:18299 (destination 1, benchmark mix, 5000 requests)
from laptop, loopback (… darwin/arm64, 14 CPUs), 2026-12-05T10:21:29Z, 2 s per step
RTT (5 sequential requests, one search, no light endpoint): min 1.894 / median 2.621 / max 11.771 ms

| offered/s | sent/s | served/s | 2xx | 503 | other | timeouts | p50 ms | p90 ms | p99 ms | p99.9 ms | max ms | KB/resp | |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 200 | 200 | 200 | 100.0 % | 0.0 % | 0.0 % | 0 | 3.00 | 10.81 | 19.40 | 24.43 | 24.43 | 14.6 |  |
| 500 | 500 | 500 | 100.0 % | 0.0 % | 0.0 % | 0 | 1.74 | 9.11 | 24.51 | 33.16 | 36.07 | 14.6 |  |
| 1000 | 1000 | 847 | 88.6 % | 11.4 % | 0.0 % | 0 | 69.21 | 85.46 | 118.49 | 120.59 | 120.96 | 13.0 | saturated |

max sustained: 500 req/s offered (500 served/s); stop: served 847/s < 95 % of offered 1000/s; errors 11.40 % > 1.00 %
```
(That is a fake one-worker node with a 1 ms service time on a busy laptop, only to show the format.
It is not a measurement.)

## Method

- **Request set.** `--destination N` generates the same searches as the journal's vegeta runs, bit
  for bit: `internal/mix` is a copy of `ports/go/mix` (the `RequestMix` port). The paths match
  `zcbe-node -targets N -n 5000`: nights 1/3/7/14 × occupancies A2/A2C2/A3, dates, lead times,
  channels, markets and rooms of the benchmark mix. A test pins this. Requests are sent in order
  and cycled, like vegeta. **The destination id says nothing about its size; the node's catalog
  does.** With `-Dzcbe.hotels=10,100,1000` or the golden catalog (`ports/golden`) destination 1
  has 100 hotels ("d100") and destination 2 has 1000 ("d1000"). The search node's *default*
  benchmark catalog is 10/50/100/500/1000 hotels, so there destination 1 is 50 hotels and 2 is 100
  (the mislabelled Hetzner run of 2026-12-05, see the journal). State hotel counts, not ids.
- **Open model, no coordinated omission.** Request *i* of a step at rate *r* is due at
  `start + i/r`, in integer nanoseconds so there is no drift. The pacer wakes up, sends everything
  that is due, and sleeps until the next one. Latency is measured from the *intended* start, so if
  the server or the generator falls behind, the wait shows up in the latency instead of being
  hidden. At `--max-inflight` the pacer blocks, and that wait counts too. The send lag (actual send
  minus intended send) is reported per step. If its p99 is above 10 ms, or sent/s is below the
  offered rate, the report warns that the client may be the bottleneck.
- **Connections.** One keep-alive pool (`net/http`) with up to `--max-inflight` connections, no
  proxy, no compression. `--timeout` applies to each request from its actual send.
- **Histogram.** `internal/hist` is a log-linear histogram in the HdrHistogram style, in
  nanoseconds. Below 256 ns every value has its own bucket. Above that, each power of two is split
  into 128 sub-buckets, so the relative error is < 0.8 % over the whole range. Percentiles report
  the bucket's upper edge, so they never under-report. Count, min, max and mean are exact. Each step
  keeps two histograms: all requests (as vegeta reports, so 503s and timeouts are included) and
  2xx only.
- **Per step.** Offered rate, sent/s, served/s, status counts (2xx, 503, other, timeouts,
  connection errors), p50/p90/p99/p99.9/max, and bytes per response. Served/s is 2xx divided by
  the time from the first send to the last response (at least the step length). It is vegeta's
  throughput and the journal's "served/s".
- **Saturation.** A step is saturated if served/s < `--min-achieved` × offered (95 %), or if
  non-2xx > `--max-errors-pct` (1 %), or if p99 > `--max-p99` (when set). The ladder stops at the
  first saturated step and keeps that step in the result. `max_sustained_rate` is the last rate
  that passed. Each step waits for its stragglers (bounded by the timeout) before the next one
  starts.
- **RTT baseline.** Before the ladder: one unrecorded request to open the connection, then 5
  sequential requests to `--rtt-path` (`/health`). If that endpoint does not answer 2xx, a search
  is used instead and the result says so (`rtt.fallback`). The Java `search-node` and `Router`
  answer `GET /health` with a constant tiny JSON and no search (since 2026-12-06); the Go and C
  ports do not yet, and the Rust node gets it separately, so on those the RTT includes one search. The
  RTT is reported apart from the steps, together with the machine (hostname, OS/arch, CPUs,
  `--label`).
- **Requests per CPU-second.** The comparable number across machines, languages and generator
  placements. At the start and end of each step the generator reads the node's
  `GET /v2/admin/cpu` (`{"cpuNanos":…,"cpus":…,"cpuModel":"…","engine":"…"}`: CPU time of the whole
  node process, every thread). The step reports `node_cores` (CPU-seconds / wall seconds, i.e.
  cores busy on average) and `req_per_cpu_s` (2xx answers / CPU-seconds), and the report header
  shows the node's CPU model. It does not need the node saturated and does not count the
  generator's CPU, so a loopback run is fair. Java reads the JVM's process CPU time (GC and JIT
  included); Rust reads `/proc/self/stat` (Linux only, 10 ms resolution). A node without the
  endpoint just gets no such columns; `--cpu-path ""` turns it off. Below ~30 % of a core the
  figure is pessimistic: idle costs (GC, timers, JIT) are spread over few requests.
- **Live stream.** With `--live`, one JSON line per second: `{"type":"tick","t":…,"offered_rate":…,"responses":…,"ok_2xx":…,"status_503":…,"other":…,"timeouts":…,"p50_ms":…,"p99_ms":…,"errors_pct":…}`.
  The values are counted by completion time within that second. After each step there is also a
  `{"type":"step",…}` line. The hosted mode sends the same objects as SSE events, and the web panel
  will read that stream.
- **Caveats.** On one machine the generator competes with the node for CPU (see the loopback caveat
  in `docs/results/JOURNAL.md`). For clean numbers, run it on another machine on the same LAN or
  VLAN, give it a `--label`, and compare its RTT. On a quiet laptop with the generator alone, the
  pacer holds tens of thousands of req/s. Above that, use several instances.

## Hosted mode (`serve`)

```sh
./zcbe-load serve --listen :8090 --allow-target http://search-node:8080,http://rust-node:8080 \
  --max-rate 20000 --max-duration 3m --max-step 30s --cooldown 1m --label "Hetzner (Cloudfleet)" \
  --results-dir /data/results --audit-log /data/audit.jsonl --cors-origin https://zcbe.example

curl -s -XPOST localhost:8090/tests -d '{"target":"http://search-node:8080","rates":[1000,2000,4000],"step_s":10,"destination":1}'
# {"events":"/tests/3f…/events","id":"3f…","proof":"allow-list","result":"/tests/3f…","share":"/results/3f…","status":"/tests/3f…"}
curl -N localhost:8090/tests/3f…/events   # SSE: event tick | step | result | error
curl -s localhost:8090/tests/3f…          # status, and the result JSON once done
curl -s localhost:8090/results/3f…        # the persisted, shareable result (stable id)
```

API:

| | |
|---|---|
| `GET /config` | caps, allow-listed targets, whether proven targets are accepted, the service's label |
| `POST /challenges` `{target}` | the token the target's origin must publish (or `exempt` for allow-listed targets) |
| `POST /tests` `{target, rates, step_s, destination, requests}` | starts a test: 201, or 400 (caps), 403 (not allowed / no proof), 429 (busy or cool-down, with `Retry-After`) |
| `GET /tests/{id}` | status; the result once done |
| `GET /tests/{id}/events` | SSE: replays every event so far, then streams new ones until `result` (or `error`); a comment every 15 s keeps proxies from closing it |
| `GET /results/{id}` | the finished test as a JSON record (target, proof, request, result, error); from memory, else from `--results-dir`; 409 while running |
| `GET /healthz` | probes |

**Who may be loaded.**
- **Allow-listed targets** (`--allow-target`, our own nodes) need no proof. For them the generator
  also reads `/v2/admin/cpu` (requests per CPU-second).
- **Any other target is refused (403) by default.** With `--accept-proven-targets` the service
  loads a target only after it proves its owner opted in, as ACME's http-01 / dns-01:
  1. `POST /challenges {"target":"https://engine.example"}` answers a token (`zcbe-` + 32 hex
     digits) for the target's **origin** (scheme, host, port), with where to publish it;
  2. the owner serves it as the whole body of a 200 at `https://engine.example/.well-known/zcbe-challenge`
     (no redirects), **or** as a TXT record at `_zcbe-challenge.engine.example`;
  3. every `POST /tests` checks it again (5 s timeout) before sending a single search, so removing
     the token revokes the consent. The result records which proof passed (`http`, `dns`, `allow-list`).

  The token is an HMAC of the origin under the service's secret (`--secret-file`, created if
  missing; without it a random key per process, so tokens change on restart): nothing is stored per
  challenge, so asking for tokens costs no memory. Without a login, a token is per origin, not per
  person: once an origin publishes it, anyone who can reach this service may load that origin, within
  the caps and cool-down.
- **Proven targets get a guarded client**: redirects are never followed (a 3xx counts as "other";
  for allow-listed targets too), and connections to private, loopback, link-local, CGNAT, multicast
  or unspecified addresses are refused at dial time, after DNS resolution, so a name that
  resolves elsewhere after the proof (DNS rebinding) still cannot reach the cluster's network.
  `--allow-private-targets` lifts that for local testing only.

**Limits.** Rates are capped by `--max-rate`, each step by `--max-step`, the whole ladder (steps ×
step) by `--max-duration`. At most `--max-concurrent` tests run at once (default 1), one at a time
per origin, and after a test ends its origin rests for `--cooldown` (default 1 min; 429 with
`Retry-After` meanwhile).

**Audit log** (`--audit-log`, JSON lines; `-` = stderr, the default): every challenge, every
refusal (with the HTTP code and reason), every test started and finished (with the proof, rates,
step, destination, max sustained rate), with the client address and `X-Forwarded-For` as received.

**Results** (`--results-dir`): each finished test is written atomically as `<id>.json`. The id is
16 random hex digits (not guessable from another result); `GET /results/{id}` serves it after a
restart or from another replica sharing the directory. Without the flag, results live in memory
(the last 100 tests). Each record carries a note: searches only, synthetic test traffic, no bookings;
latency includes the network from the generator (see `rtt` and `machine.label`).

**CORS** (`--cors-origin`): browser origins allowed to call the API directly, for the web panel
(`web/src/pages/load-test.astro`). In `npm run dev` the site proxies `/load-api` to the service
instead (`ZCBE_LOAD`, default `http://localhost:8091`), so no CORS is needed there.

**No login yet: expose `serve` only inside the cluster** (ClusterIP service, no ingress, or a
NetworkPolicy that admits only the web panel's backend), or behind an authenticating proxy. The
proof stops it from loading third parties, not from being used by anyone who reaches it: up to
`--max-rate` req/s against our nodes, or against any origin that published a token. Opening it to
the public needs the author's OK (docs/design/load-suite.md, "Order").

## Left for later

- **Login** (GitHub or email) and per-user caps; tokens per (user, origin) instead of per origin.
  A daily budget per origin (total requests), not only per test.
- `/health` on the Go and C ports (Java search node and router have it since 2026-12-06; Rust is
  being done separately), so the RTT baseline does not include a search there.
- The result should say what the target claims to support (catalog shape, hotels, plans), for
  comparability (load-suite "Comparability"). Today the panel asks for the hotel count and the
  result only has the destination id.
- Several generator pods for rates above what one node can send. Per-step CPU usage of the
  generator itself.
- A deployment of `serve` (manifest, PVC for `--results-dir`, NetworkPolicy) and of the panel
  pointing at it: not done; the panel has only been run locally.
