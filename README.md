# Zero-contention booking engine

[![CI](https://github.com/miguelperezcolom/zero-contention-booking-engine/actions/workflows/ci.yml/badge.svg)](https://github.com/miguelperezcolom/zero-contention-booking-engine/actions/workflows/ci.yml)

A hotel availability and pricing engine built to test one thesis: **most of the cost of a hotel
search is contention, not computation.** Remove the network, the database and the locks from the
search path, keep everything a search needs in the memory of one process, and a single CPU core
answers more than a thousand searches per second, with a complete contract model.

- A 2012 Raspberry Pi 1 (one 700 MHz core) prices a hotel in about **76 µs**.
- One core of a laptop serves **~1,600 searches per second** over a 1,000-hotel destination, and
  ~25,000 per second over a 100-hotel one.
- Over HTTP, one worker thread serves 8,000 searches per second (100 hotels, p99 under 3 ms).

What numbers does yours deliver? Everything here is reproducible.

**Try it:** [zcbe-demo.netlify.app](https://zcbe-demo.netlify.app) (a demo hotel site on a live
search node) and [the engine in your browser](https://zcbe-demo.netlify.app/try-in-your-browser/)
(the Rust port compiled to WebAssembly, no server involved). Hotels, prices and any bookings in the
demo are fictional test data: nothing is ever reserved or charged.

## How it works

CQRS taken to the extreme:

- **Write side** (`backoffice`): contracts as periods in Postgres, edited in a backoffice
  (Spring Boot + [Mateu](https://github.com/miguelperezcolom/mateu)) where a tariff is edited and
  published as one unit. Validating a tariff builds exactly the binary snapshot the search nodes
  will load.
- **Events**: every change writes its event in the same transaction (outbox); a relay publishes it
  to Kafka (compacted topics: hotel snapshots and inventory, keyed by hotel). A new search node
  starts by reading the topics, never the database.
- **Read side** (`search-node`): an immutable catalog of snapshots in memory, one chunk per
  destination, swapped atomically when an event arrives. A search does one volatile read and then
  only walks arrays: no locks, no allocation, integer money.
- **Bookings** never trust the search: they price and lock again against the source of truth.
- **API**: the [easytravelapi](https://github.com/miguelperezcolom/easytravelapi) v2 draft,
  [docs/api/easytravelapi-v2.md](docs/api/easytravelapi-v2.md).

The contract model is complete on purpose: rate plans with channels, markets and sell windows;
per-room, per-person and occupancy-table pricing; child bands; full restrictions (closed, CTA, CTD,
min/max stay on arrival and through, advance); allotment, free sale and on request; stop sales;
mandatory supplements; offers (percent, free nights, fixed, combinable or not); markups for net
rates; commissions; cancellation tiers; tourist tax. See [docs/design/model-v2.md](docs/design/model-v2.md).

## Modules

| Module | What it is |
|---|---|
| `engine-core` | the search engine: snapshots, rules, search, valuation (no dependencies, Java 11+) |
| `engine-datagen` | reproducible synthetic catalogs and request mixes |
| `engine-projection` | contracts (periods) → binary snapshots |
| `engine-bench` | JMH benchmarks and the golden data for the ports |
| `search-node` | HTTP API (`/v2/hotel/available`, `/v2/hotel/valuation`) on the JDK HTTP server; Kafka feed |
| `backoffice` | write model, backoffice screens (tariff editor, inventory calendar, hotel overview), outbox |
| `web` | the demo hotel website (Astro, static, deployed on Netlify) |
| `ports/` | the same engine in Go, Rust and C (plus WebAssembly), returning exactly the Java results on the golden data |
| `deploy/` | local docker-compose (Postgres, Kafka), the demo on Kubernetes, Netlify, benchmark pods |

## Reproduce

Requirements: JDK 21+, Maven, Docker (backoffice only).

```bash
mvn clean install                                   # build and run the tests
java -jar engine-bench/target/benchmarks.jar        # JMH; see engine-bench/.../BenchMain for profiles
java -jar search-node/target/search-node.jar        # API on :8080 with the synthetic catalog
```

The whole system, locally:

```bash
docker compose -f deploy/local/docker-compose.yml up -d          # Postgres :5433, Kafka :9094
java -jar backoffice/target/backoffice-*.jar --zcbe.kafka=localhost:9094 \
     --zcbe.events.republish-on-startup=true                     # backoffice on :8090
java -Dzcbe.kafka=localhost:9094 -jar search-node/target/search-node.jar
cd web && npm install && npm run dev                             # see web/README.md for the API base
```

The ports: see [ports/README.md](ports/README.md) (golden data, and one command per language to
test and benchmark).

Every measurement, including the failed optimisation attempts and the mistakes, is logged in
[docs/results/JOURNAL.md](docs/results/JOURNAL.md).

## License

[Apache License 2.0](LICENSE).
