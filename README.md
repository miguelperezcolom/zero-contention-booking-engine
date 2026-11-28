# Zero-contention booking engine

A hotel availability and pricing engine built to test one thesis: **most of the cost of a hotel
search is contention, not computation.** Remove the network, the database and the locks from the
search path, keep everything a search needs in the memory of one process, and a single CPU core
answers more than a thousand searches per second, with a complete contract model.

- A 2012 Raspberry Pi 1 (one 700 MHz core) prices a hotel in about **76 µs**.
- One core of a laptop serves **~1,600 searches per second** over a 1,000-hotel destination, and
  ~25,000 per second over a 100-hotel one.
- Over HTTP, one worker thread serves 8,000 searches per second (100 hotels, p99 under 3 ms).

What numbers does yours deliver? Everything here is reproducible.

## How it works

CQRS taken to the extreme:

- **Write side** (`backoffice`): contracts as periods in Postgres, edited in a backoffice
  (Spring Boot + [Mateu](https://github.com/miguelperezcolom/mateu)). Publishing a contract
  projects it into a compact binary snapshot.
- **Read side** (`search-node`): an immutable catalog of snapshots in memory, swapped atomically
  when a change arrives. A search does one volatile read and then only walks arrays: no locks, no
  allocation, integer money.
- **Bookings** never trust the search: they revalidate against the source of truth.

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
| `search-node` | HTTP API (`/v2/hotel/available`, `/v2/hotel/valuation`) on the JDK HTTP server |
| `backoffice` | write model and backoffice screens |
| `web` | a demo hotel website using the API (Astro) |
| `ports/` | the same engine in Go, Rust and C, checked against the Java results |

## Reproduce

Requirements: JDK 21+, Maven, Docker (backoffice only).

```bash
mvn clean install                                   # build and run the tests
java -jar engine-bench/target/benchmarks.jar        # or: see engine-bench/.../BenchMain for profiles
java -jar search-node/target/search-node.jar        # API on :8080 with the synthetic catalog
docker compose -f deploy/local/docker-compose.yml up -d && java -jar backoffice/target/backoffice-*.jar
```

### Booking end to end (phase 5, TEST bookings: nothing is reserved or charged)

```bash
docker compose -f deploy/local/docker-compose.yml up -d     # + EventConductor orchestrator on :8105 (UI admin / zcbe-local)
java -jar backoffice/target/backoffice-*.jar --zcbe.kafka=localhost:9094 \
     --zcbe.eventconductor.url=http://localhost:8105 --zcbe.events.republish-on-startup=true
java -Dzcbe.kafka=localhost:9094 -jar search-node/target/search-node.jar   # search fed by the backoffice
cd web && ZCBE_BACKOFFICE=http://localhost:8090 npm run dev                # "Book (test)" on each result
```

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
