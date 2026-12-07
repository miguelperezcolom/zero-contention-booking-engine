# Zero-contention booking engine

[![CI](https://github.com/miguelperezcolom/zero-contention-booking-engine/actions/workflows/ci.yml/badge.svg)](https://github.com/miguelperezcolom/zero-contention-booking-engine/actions/workflows/ci.yml)

A hotel availability and pricing engine built to test one thesis: **most of the cost of a hotel
search is contention, not computation.** Remove the network, the database and the locks from the
search path, keep everything a search needs in the memory of one process, and a single CPU core
answers more than a thousand searches per second, with a complete contract model.

- A 2012 Raspberry Pi 1 (one 700 MHz core) prices a hotel in about **76 µs**, and serves **~40 searches
  per second over HTTP** on a 100-hotel destination (over Wi-Fi, model v3, every request shape).
- One core of a laptop serves **~1,600 searches per second** over a 1,000-hotel destination, and
  ~25,000 per second over a 100-hotel one.
- Without locks the search scales with cores: one laptop answers **2.5 million searches per second**
  on a 10-hotel destination with its 10 performance cores (about 15,000 per second on a 1,000-hotel one).
- Over HTTP on the laptop, one worker thread serves 8,000 searches per second (100 hotels, p99
  under 3 ms; load generator on the same machine, so no real network).

What numbers does yours deliver? Everything here is reproducible.

**Try it:** [the engine in your browser](https://zcbe-demo.netlify.app/try-in-your-browser/)
(the Rust port compiled to WebAssembly, no server involved).

**The live demo (switched off):** from 28 November to 7 December 2026,
[zcbe-demo.netlify.app](https://zcbe-demo.netlify.app) was a demo hotel site on live Java and Rust
search nodes (1,660 hotels), with **test bookings** (hold, book, cancel: the room left the search
results), a server-timings page and a public load test. It worked as described, and its
measurements are in [the journal](docs/results/JOURNAL.md); the servers have been switched off to
save costs. `deploy/demo/` has everything to run it again.

**Read it:** [the full article on dev.to](https://dev.to/miguel_prezcolom_34723e/a-2012-raspberry-pi-prices-a-hotel-in-76-us-and-answers-130-searches-per-second-what-does-your-3936)
— the method, the numbers, the failures.

**Watch it:** [a 1:45 video](https://youtu.be/I3mZAJbY_do) — the Pi, the numbers, and a live test
booking on the demo.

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
Model v3 ([docs/design/model-v3.md](docs/design/model-v3.md), branch `model-v3`) adds who can buy
(clients, groups, agent types, sale scopes, 256 markets, sell windows with time), contract
allotments and room uses with fallbacks, positional prices and per-tariff child bands, offers with
conditions and several benefits (upgrades, points, promo codes, loyalty), optional extras, markup
limits, tariff currency and VAT, penalty types, and bookings with rooms of different occupancies;
the Go, Rust and C ports match it byte for byte.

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
docker compose -f deploy/local/docker-compose.yml up -d          # Postgres :5433, Kafka :9094, EventConductor :8105
java -jar backoffice/target/backoffice-*.jar --zcbe.kafka=localhost:9094 \
     --zcbe.eventconductor.url=http://localhost:8105 \
     --zcbe.events.republish-on-startup=true                     # backoffice on :8090
java -Dzcbe.kafka=localhost:9094 -jar search-node/target/search-node.jar
cd web && npm install && ZCBE_BACKOFFICE=http://localhost:8090 npm run dev   # "Book (test)" on each result
```

The ports: see [ports/README.md](ports/README.md) (golden data, and one command per language to
test and benchmark).

### Test bookings (nothing is reserved or charged)


Pre-booking, booking (an EventConductor saga whose workers run in the backoffice) and cancellation:
`docs/api/easytravelapi-v2.md` (Booking); the bookings and their saga state are in the backoffice under
"Bookings". Concurrency test against a real, **scratch** Postgres (it rewrites hotel 7's allotment), e.g. a
second compose project: `ZCBE_PG_PORT=5434 ZCBE_KAFKA_PORT=9095 ZCBE_EC_PORT=8115 docker compose -p zcbe-p5 -f
deploy/local/docker-compose.yml up -d postgres` then `mvn -pl backoffice -am test -Dtest=BookingConcurrencyPgIT
-Dsurefire.failIfNoSpecifiedTests=false -Dzcbe.pg.url=jdbc:postgresql://localhost:5434/zcbe`; load and visibility:
`docs/results/phase5/run-load.sh`.

Every measurement, including the failed optimisation attempts and the mistakes, is logged in
[docs/results/JOURNAL.md](docs/results/JOURNAL.md).

## License

[Apache License 2.0](LICENSE).
