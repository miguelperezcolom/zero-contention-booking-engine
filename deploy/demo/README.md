# Public demo on Kubernetes: search node + TEST bookings

> **Switched off since 2026-12-07, to save costs.** The demo ran from 2026-11-28 to 2026-12-07 and
> worked as described below (measurements in `docs/results/JOURNAL.md`). Every deployment and
> statefulset in `zcbe-demo` and `zcbe-write` is scaled to 0 (the volumes are kept); the Netlify site
> stays up with a notice (`web/src/components/OfflineNotice.astro`) and the in-browser WASM page still
> works. To bring it back: scale `zcbe-write` up first (postgres, kafka, orchestrator, backoffice),
> then `search-node`, `search-node-rust` and `zcbe-load-gate` in `zcbe-demo` (the gate starts the load
> machine on demand), and set `LIVE_DEMO_OFF` to false in that component.

What runs where:

| Piece | Where | URL |
|---|---|---|
| Website (`web/`, static Astro) | Netlify, project `zcbe-demo` | https://zcbe-demo.netlify.app |
| Search API through the site's proxy | Netlify rewrite `/api/*` (see `web/netlify.toml`) | https://zcbe-demo.netlify.app/api/v2/destinations |
| Booking API through the site's proxy | Netlify rewrite `/api/booking/*` | https://zcbe-demo.netlify.app/api/booking/v2/hotel/prebook |
| Search node (`search-node`) | Hetzner Kubernetes cluster (context `cloudfleet-hetzner`), namespace `zcbe-demo`, existing ingress-nginx + cert-manager | https://zcbe.ec1.mateu.io/v2/destinations |
| Write side (`deploy/demo/write-side.yaml`) | same cluster, namespace `zcbe-write` | https://zcbe-booking.ec1.mateu.io (five paths only) |
| Rust search node (`deploy/demo/search-node-rust.yaml`), same catalog and contract | namespace `zcbe-demo` | https://zcbe-rust.ec1.mateu.io/v2/destinations, site: `/api/rust/*`, search page `?engine=rust` |
| Load-test service + two target nodes (`deploy/demo/load.yaml`) | namespace `zcbe-demo`, a machine of their own | https://zcbe-load.ec1.mateu.io/config, site page `/load-test` |

The write side holds the synthetic benchmark catalog (1660 hotels; destinations of 10, 50, 100, 500
and 1000 hotels, the names and ids the search node always had) in Postgres. The search node starts
empty, bootstraps from the compacted Kafka topics and follows them: a room held or sold by a TEST
booking disappears from the public search, and comes back when the hold is released or expires, the
booking is cancelled, or the nightly reset runs.

## Write side (namespace `zcbe-write`)

| Pod | Image | Requests / limits | Storage |
|---|---|---|---|
| `postgres` | `postgres:17` (databases `zcbe` = write model, `workflow` = EventConductor) | 100m / 256 Mi · 500m / 512 Mi | 10 Gi Hetzner volume |
| `kafka` | `apache/kafka:4.1.1`, single node, KRaft, heap 384 MB | 150m / 640 Mi · 1 / 768 Mi | 10 Gi Hetzner volume |
| `orchestrator` | `miguelperezcolom/orchestrator-standalone-app:2.42.1` (amd64, native here), heap 512 MB | 200m / 896 Mi · 1 / 1 Gi | — |
| `backoffice` | `miguelperezcolom/zcbe-backoffice` (multi-arch, `deploy/demo/backoffice.Dockerfile`), heap 640 MB | 250m / 1 Gi · 1.5 / 1.25 Gi | — |
| `demo-reset` | CronJob, `curlimages/curl` | 10m / 16 Mi | — |

All pods are pinned to `cx23` machines (`nodeSelector`), one replica each. Volumes instead of
`emptyDir` although the data is reset nightly: the search node drops any event older than one it
already applied, so the per-hotel event sequence must survive a restart of Postgres, and the
compacted topics are what a restarting search node bootstraps from. Cost: two extra cx23 nodes plus
2 × 10 Gi volumes (about 9 €/month while it runs).

### What is public, what is not

- **Public**: exactly `POST /v2/hotel/prebook`, `/v2/hotel/release`, `/v2/hotel/book`,
  `/v2/hotel/cancel` and `GET /v2/hotel/booking` (Ingress `booking-api`, `pathType: Exact`, host
  `zcbe-booking.ec1.mateu.io`), reached by the browser only through the Netlify proxy.
- **Not public** (404 from ingress-nginx): the Mateu backoffice UI (`/`), `/api/events/*`,
  `/api/bookings/*` (hotel decisions), `/api/admin/reset`, the orchestrator (no Ingress at all), Postgres
  and Kafka (ClusterIP; NetworkPolicies allow Postgres and the orchestrator only from `zcbe-write`,
  Kafka also from `zcbe-demo`, the backoffice from `zcbe-write` and `ingress-nginx`).
- For an operator: `kubectl -n zcbe-write port-forward svc/backoffice 8090:8090` (backoffice UI) and
  `kubectl -n zcbe-write port-forward svc/orchestrator 8105:8080` (EventConductor UI, user `admin`,
  password = secret key `ec-password`).

### Guards

- Per client (Netlify's `X-Nf-Client-Connection-Ip`, else `X-Forwarded-For`): **1 write/s, burst 5**
  (prebook, release, book, cancel) and 4 reads/s, burst 10 (`GET /v2/hotel/booking`, polled every
  0.5 s by the booking page while the saga runs); 429 past them. In the backoffice
  (`BookingRateLimit`): behind the cluster's load balancer nginx sees every request coming from a
  handful of internal addresses, so its own `limit-rps` (20/s, burst ×3, 20 connections) is in
  practice a global ceiling, kept as a flood backstop. Forgeable by direct callers, like the search
  node's limit.
- At most **200 live holds** in total (503 past it); a hold lasts 15 minutes.
- Test bookings only: `TEST-` references, `"test": true` and the notice in every response, no
  payment fields, example e-mail domains only, nothing is ever sent. On-request rooms stay pending
  (nobody accepts them on the public demo) until the nightly reset.

### Nightly reset

CronJob `demo-reset`, 04:00 UTC: `POST /api/admin/reset` (header `X-Reset-Token`, secret key
`reset-token`; the endpoint exists only when `zcbe.reset.token` is set). In one transaction it deletes
every booking, hold and inventory usage row, deletes and re-seeds the contracts (`zcbe.seed.hotels`),
keeping each hotel's event sequence; then it republishes every hotel's snapshot with newer versions,
so the search node follows without a restart. EventConductor processes still waiting for a deleted
hold finish as no-ops. Run it by hand:

```bash
kubectl --context cloudfleet-hetzner -n zcbe-write create job --from=cronjob/demo-reset demo-reset-now
kubectl --context cloudfleet-hetzner -n zcbe-write logs -f job/demo-reset-now
```

### Deploy from scratch

```bash
K="kubectl --context cloudfleet-hetzner"
$K create namespace zcbe-write
# secrets: generate them, never commit them
$K -n zcbe-write create secret generic zcbe-write \
    --from-literal=pg-password=<random> --from-literal=workflow-db-password=<random> \
    --from-literal=ec-password=<random> --from-literal=ec-api-key=<random> --from-literal=reset-token=<random>
$K -n zcbe-write create configmap zcbe-workflows --from-file=backoffice/src/main/resources/eventconductor/workflows
$K apply -f deploy/demo/write-side.yaml
$K -n zcbe-write logs -f deploy/backoffice | grep -m1 "republished"   # seed + first snapshots (~2 min)
$K apply -f deploy/demo/search-node.yaml                                 # now bootstraps from Kafka
```

Order matters only the first time: the search node waits up to 5 min for the topics, but bootstraps
from whatever they hold when it finds them.

### Redeploy the backoffice

```bash
mvn -B clean install -DskipTests -pl backoffice -am
docker buildx build --platform linux/amd64,linux/arm64 -f deploy/demo/backoffice.Dockerfile \
    -t miguelperezcolom/zcbe-backoffice:<tag> --push .
# bump the tag in deploy/demo/write-side.yaml, then
kubectl --context cloudfleet-hetzner apply -f deploy/demo/write-side.yaml
```

### Event topics: partitions

`zcbe.snapshots` and `zcbe.inventory` have **16 partitions**; key = hotel id (compaction per hotel),
partition = destination id mod 16 (`EventPartitions`), so a sharded node (`-Dzcbe.destinations`)
reads only its partitions. The demo node serves every destination and reads all 32. Producer and
node take the count from the topic's metadata; it cannot be changed in place (Kafka would only add
partitions, and hotels would no longer be where `d mod P` says). To change it, or to move topics
created with one partition (before backoffice 0.1.1):

```bash
K="kubectl --context cloudfleet-hetzner"
$K -n zcbe-write scale deploy/backoffice --replicas=0
for t in zcbe.snapshots zcbe.inventory; do
  $K -n zcbe-write exec kafka-0 -- /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --delete --topic $t
done
$K -n zcbe-write delete job kafka-topics && $K apply -f deploy/demo/write-side.yaml   # topics again, backoffice back
$K -n zcbe-write logs -f deploy/backoffice | grep -m1 "republished"                  # every snapshot (~2.5 min)
$K -n zcbe-demo rollout restart deploy/search-node                                    # bootstraps again
```

The search node keeps serving its catalog until it is restarted (it no longer receives events while
the topics are gone).

### CORS

The browser calls the booking API through the Netlify proxy, which forwards the browser's `Origin`
(`https://zcbe-demo.netlify.app`). The backoffice allows, by default, that origin, its deploy previews
(`https://*--zcbe-demo.netlify.app`), localhost and 127.0.0.1; any other origin gets `403 Invalid CORS
request`. Change it with `-Dzcbe.booking.allowed-origins=<comma-separated Spring origin patterns>`.

A changed workflow definition: recreate the ConfigMap (`create configmap ... --dry-run=client -o yaml |
kubectl apply -f -`) and `rollout restart deploy/orchestrator`. Stop the write side:
`kubectl -n zcbe-write scale deploy/backoffice deploy/orchestrator sts/kafka sts/postgres --replicas=0`
(the search node keeps serving what it has; it needs Kafka only to start). Remove it:
`kubectl delete namespace zcbe-write` (deletes the volumes too).

## Search node: limits and protection

- Pod: requests 500m CPU / 1 GiB, limits 1 CPU / 1 GiB; heap 512 MB, pre-touched on transparent huge
  pages (catalog ~220 MB).
- 5 s of warm-up searches before the node listens (`-Dzcbe.warmup`), so the first visitor does not
  pay for the JIT.
- 2 worker threads behind a bounded queue of 64: past saturation the node answers 503 at once.
- `limit` capped at 100 hotels per page (`-Dzcbe.maxLimit`); `repeat` capped at 5 (`-Dzcbe.maxRepeat`).
- 20 requests/s per client (`-Dzcbe.rateLimit`, 429). The client is Netlify's
  `X-Nf-Client-Connection-Ip`, else `X-Forwarded-For`; forgeable by direct callers, so it only stops
  casual abuse.
- Never shares a machine with a benchmark pod (`app: zcbe-bench` anti-affinity).
- No extra load balancer: the cluster's ingress (with its own LB) and a Let's Encrypt certificate.

## Reading `computeNanos`

`meta.computeNanos` times only the search, but a lone request on this shared-vCPU machine runs with
cold CPU caches and is several times slower than the back-to-back figure JMH reports for the same
hardware. `&repeat=5` adds `meta.warmComputeNanos` (median of 4 more runs of the same search), which is
the number to compare with JMH. Also note that Hetzner does not fix the CPU of the cx23 type (Intel
Skylake or AMD EPYC, the EPYC about twice as fast here): compare with a benchmark run on the same node.

## Redeploy the node

```bash
mvn -B clean install -DskipTests -pl search-node -am
docker buildx build --platform linux/amd64,linux/arm64 -f deploy/demo/Dockerfile \
    -t miguelperezcolom/zcbe-search-node:<tag> --push .
# bump the image tag in deploy/demo/search-node.yaml, then
kubectl --context cloudfleet-hetzner apply -f deploy/demo/search-node.yaml
```

Stop it (the autoscaler removes the machine once it is empty), and start it again:

```bash
kubectl --context cloudfleet-hetzner -n zcbe-demo scale deploy/search-node --replicas=0
kubectl --context cloudfleet-hetzner -n zcbe-demo scale deploy/search-node --replicas=1
```

Remove everything: `kubectl --context cloudfleet-hetzner delete namespace zcbe-demo`.

## Rust node and load-test panel

`search-node-rust.yaml`: the Rust port (`ports/rust`, image `miguelperezcolom/zcbe-search-node-rust`,
built from `ports/rust` with its Dockerfile) with the Java node's limits (2 search threads, queue 64,
pages ≤ 100, 20 req/s per client, `repeat` ≤ 5). It reads the same topics, so both engines show the same
hotels, prices and TEST holds. Java stays the site's default engine.

`load.yaml`: `zcbe-load serve` and two **dedicated** targets (`load-target-java`, `load-target-rust`,
same images, fed by the same topics). The panel never loads the public demo nodes: the targets carry
`app: zcbe-bench`, which the demo nodes' anti-affinity keeps on other machines. Only those two targets
are allowed (no `--accept-proven-targets`: engines that are not ours cannot be loaded until there is a
login). Caps: one test at a time, ≤ 5,000 req/s, ≤ 20 s per step, ≤ 2 min per test, 1 min cool-down.

**The machine runs only while someone tests.** The public API is `zcbe-load gate` (always on, ~10 m CPU,
on the shared nodes, never on the test machine). The three machine deployments are at 0 replicas;
`POST /machine/start` (the panel's "Start the test machine") scales them to 1, the autoscaler adds a
cx23, the targets load the catalog from Kafka and the generator warms them up for 45 s before accepting
a test (`machine`: off → starting → warming → on in `GET /config`, 3–4 min from scratch). After 20 min
without a test the gate scales them back to 0 and the autoscaler removes the machine. Results and the
audit log live on the gate's 10 Gi volume (`/data`), so result links work while the machine is off.
Only `/config`, `/machine/start`, `/tests*` and `/results*` are routed by the ingress; the browser calls
it directly (CORS for the site's origin only), not through Netlify, because the event stream lasts
minutes.

The website is redeployed separately: see `deploy/netlify/README.md`.
