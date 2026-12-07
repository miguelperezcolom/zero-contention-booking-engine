# Rust port

The search engine of `engine-core` (model v3, docs/design/model-v3.md) in Rust: same binary snapshots
(`ZCBS` format 2), same rules, same integer money, same pruning and tie-breaks, **same results as Java
on all 3169 golden requests** (900 RequestMix + 269 edge cases, the v3 ones in destinations 110-115,
+ 2000 oracle-certified random requests).
Model v3 covered: audience (client, client group, agent type, sale scope, 256 markets, sell window
in minutes), inventory pools and uses (lines, fallbacks, shares, pools bound to the house), positional
prices and per-plan child bands, offers v3 (benefit groups, conditions, weekdays, room/board
upgrades; points are ignored by the search), optional extras, markup limits, plan exchange rate, VAT,
and mixed occupancies (`SearchRequest::room`, depth-first assignment as `SearchEngine.searchMixed`).
Safe Rust: no `unsafe` in the library, the node or the wasm build (the only `unsafe` is the
counting allocator of the zero-allocation test).

| file | what | Java counterpart |
|---|---|---|
| `src/codec.rs` | `ZCBS` snapshot, `ZCBI` inventory event, `ZCBB` bundle (port only) | `SnapshotCodec` |
| `src/snapshot.rs` | packed read model; one field list generates struct + decoder | `HotelSnapshot` |
| `src/catalog.rs` | immutable catalog + destination index + labels; `CatalogRef` = `ArcSwap<Catalog>` | `Catalog`, `CatalogRef`, `StaticInfo` |
| `src/engine.rs`, `src/rules.rs` | the search (hot path) | `SearchEngine`, `Rules`, `Bits` |
| `src/request.rs`, `src/result.rs` | caller-owned request (+ fixed-size scratch) and result | `SearchRequest`, `SearchResult` |
| `src/mix.rs` | benchmark request mix, bit-exact `SplittableRandom` | `RequestMix` |
| `src/api.rs`, `src/bin/node.rs` | the HTTP contract of search-node (availability, valuation, destinations, admin) | `SearchNode`, `Query`, `JsonWriter`, `RateConditions`, `RateLimiter` |
| `src/valuation.rs` | per-night valuation of one option | `Valuator`, `ValuationGrid` |
| `src/feed.rs` | applies snapshot / inventory / tombstone events, one swap per batch | `CatalogFeed`, `DestinationFilter`, `Visibility` |
| `src/kafka.rs` (feature `kafka`) | the feed's Kafka transport (rskafka) | `KafkaFeed` |
| `kafka-it.py`, `Dockerfile` | integration test against a real Kafka and the Java node; image | `SyntheticPublisher`, `SyntheticChange` |
| `src/bin/bench.rs` | single-thread latency harness | `SearchBenchmark.search` |
| `wasm/` | WebAssembly build + browser demo | — |

Needs the golden data first (`ports/golden`, see `ports/README.md`; or set `ZCBE_GOLDEN`).

## Golden test

```
cargo test --release
```

`tests/golden.rs` runs every request of `requests.csv` and diffs every line against
`expected.csv`, new columns included (line, priced room and board, per-room assignment of mixed
options), and checks that `mix.rs` regenerates the RequestMix part of `requests.csv` exactly;
`tests/no_alloc.rs` asserts 0 allocations in all those searches (a mixed-occupancy request allocates
its per-room requests once, when built with `room(...)`, as in Java).

## Benchmark (one command)

```
./bench.sh                                # destinations 10/100/1000 hotels, 7 nights, 2 adults
./bench.sh --nights 3,7,14 --occupancy A2,A2C2,A3
```

Builds with `RUSTFLAGS=-C target-cpu=native` (override with `RUSTFLAGS=...`), release profile with
fat LTO and one codegen unit. Methodology of engine-bench `SearchBenchmark.search` (JMH
SampleTime): one operation = one search over the whole destination, cycling over the same 4096
requests of the RequestMix, one thread, warm-up 5 × 1 s, measurement 5 × 2 s, every operation
timed (the timer overhead, ~16 ns on an M3, is printed and included). It prints mean, p50, p99,
p99.9, searches/s and ns per hotel, plus `uptime` before and after.

Same-catalog Java run for comparison (the golden catalog has destination ids 0/1/2 = 10/100/1000 hotels):

```
java -cp engine-bench/target/benchmarks.jar org.openjdk.jmh.Main 'SearchBenchmark.search$' \
  -p hotels=10,100,1000 -p nights=7 -p occupancy=A2 -f 1 -wi 5 -w 1 -i 5 -r 2 \
  -jvmArgsAppend "-Dzcbe.hotels=10,100,1000"
```

## HTTP node

Ready to replace the Java `search-node` behind the public demo (docs/design/load-suite.md, "Engine
behind the public demo"): same endpoints, same JSON byte for byte (timings aside), same errors,
same admission control, catalog fed by the write side's Kafka topics.

```
cargo run --release --bin node -- --kafka localhost:9094 --threads 2 --queue 64 --max-limit 100 --rate-limit 20 --max-repeat 5
cargo run --release --bin node -- --port 8080 --threads 1 --queue 128      # no --kafka: the golden catalog
curl 'localhost:8080/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-5-9&limit=5'
./http-bench.sh 18181 1                   # vegeta ladder (needs vegeta), 10 s per rate
```

| option (`--name value` or env `ZCBE_NAME`) | default | Java (`-Dzcbe.*`) |
|---|---|---|
| `--port` | 8080 | `port` |
| `--threads` (search threads) | CPUs | `threads` |
| `--queue` (bounded queue, 503 past it) | 128 | `queue` |
| `--max-limit` (largest page) | 1000 | `maxLimit` |
| `--max-repeat` (`&repeat=N`) | 1 | `maxRepeat` |
| `--rate-limit` (per client, requests/s; 0 = off) | 0 | `rateLimit` |
| `--destinations` (shard: `0-17`, `3,7,20-29`) | every one | `destinations` |
| `--kafka` (`host:port[,host:port]`) | none: golden catalog | `kafka` |
| `--kafka-wait` (seconds to wait for the topics) | 60 | `kafka.wait` |
| `--kafka-all-partitions` | off | `kafka.all-partitions` |
| `--snapshots-topic`, `--inventory-topic` | `zcbe.snapshots`, `zcbe.inventory` | fixed |
| env `ZCBE_FEED_LOG=false` (one line per live swap) | on | `feed.log` |

Shape: one IO thread (tokio current-thread runtime + hyper http1, the role of the JDK HttpServer
dispatcher) and a fixed pool of search threads behind a bounded queue; when the queue is full the
IO thread answers **503** `{"error":"overloaded, retry later"}` with `Retry-After: 1` without
searching. A panic inside a search costs that request (500), not the worker. Dependencies:
`hyper`, `hyper-util`, `http-body-util`, `tokio` behind the default `node` feature (chosen over a
hand-written std server because a per-request bounded queue with keep-alive connections needs an
event loop; over axum because routing a handful of paths does not need a framework).

### Contract (compared endpoint by endpoint with SearchNode.java)

| endpoint | where | notes |
|---|---|---|
| `GET /v2/hotel/available` | search pool | `limit` (1..max, default min(50, max)), `offset`, `repeat` (`meta.repeat`, `meta.warmComputeNanos`), rooms, `extraRooms`, channel, market, buyer, promo, loyalty, `extras`; names, stars, plan names from the feed's labels; `pricedRoomId`/`pricedBoardId` on upgrades; `rooms[]` and no `rateId` for mixed occupancies; `rateId` with the hotel id, the priced room/board and the `~` conditions suffix; 421 for a destination the shard does not serve |
| `GET /v2/hotel/valuation?rateId=` | search pool | ported (`valuation.rs`): nights, offers, packages, markup, tax, cancellation tiers; 400 malformed, 404 unknown hotel, 409 no longer available |
| `GET /v2/destinations` | search pool | synthetic destination names (engine-datagen), hotel counts, horizon |
| `GET /v2/admin/status` | IO thread | `ready`, `hotels`, `destinations`, `feed{...}`, `visibilityMicros{...}` as Java, plus `kafka{...}` and `engine` |
| `GET /v2/admin/hotel?hotelId=` | IO thread | version served (-1 if unknown) |
| `GET /v2/admin/cpu` | IO thread | `engine: "rust"`; CPU time on Linux |
| `GET /health` | IO thread | **Rust only**: no search, no queue, no rate limit (probes) |

Errors: `{"error":"..."}` with Java's statuses and messages (`<name> required`, `<name> must be an
integer`, `... must be yyyy-mm-dd`, `occupancy must be adults[-childAge]*`, `checkout must be 1..60
nights after checkin`, `rooms must count every room: ...`, anything a request refuses: `bad request`).
429 `too many requests, retry later` + `Retry-After: 1` past `--rate-limit` (client = Netlify's
`X-Nf-Client-Connection-Ip`, else the first `X-Forwarded-For`, else the peer). CORS on every
answer (`Access-Control-Allow-Origin: *`, `Allow-Headers: Authorization, Content-Type`), OPTIONS 204,
other methods 405 `only GET`.

Differences left, on purpose or harmless: unknown paths get a JSON 404 (the JDK server matches
context prefixes and answers an HTML 404); admin endpoints never wait behind searches (Java runs them
in the pool); a fed node with an empty catalog lists no destinations (Java lists its `zcbe.hotels`
spec's) and the horizon comes from the catalog, not from a `DatasetSpec` (the same dates for the
synthetic catalog); no `zcbe.warmup` (no JIT to warm); the port also accepts `bookingMinute` and the
golden files' syntax `extraRooms=2/5;1/`, `extras=1:2;3:1`; malformed `%` escapes are decoded
leniently (Java: 400). Without labels (golden catalog) names are Java's placeholders (`Hotel <id>`,
`Plan <p+1>`, 0 stars).

### Events: the catalog from Kafka

As `KafkaFeed` + `CatalogFeed`: no consumer group, no committed offsets; the node assigns itself the
partitions of `zcbe.snapshots` and `zcbe.inventory` it needs (all, or `d mod P` of its
`--destinations`), reads them from the beginning up to the end offsets taken at start (the topics
are compacted: the latest state of every hotel), **then** listens; one feed thread follows the topics
and applies each fetched batch as one batch: one `Catalog::with_changes` (a copy of the reference
arrays; indexes shared unless hotels were added, moved or removed) and one `ArcSwap` store.
Searches load the catalog once per request and never lock. Versions, parked inventories (an
inventory overtaking its snapshot), tombstones (a hotel leaving a partition), shard filtering and
labels (headers `zcbe-hotel-name`, `zcbe-stars`, `zcbe-plan-names`) follow the Java feed rule for
rule (`tests/feed.rs` ports `CatalogFeedTest`). Undecodable records are rejected, counted
(`feed.rejected`) and logged (the first ten, then one in a thousand): corrupt or truncated input,
trailing bytes, negative allotments and the **model v2 wire format** (snapshot format 1, which the
v3 Java codec refuses too).

**Kafka client: `rskafka`** (pure Rust, InfluxData), feature `kafka` (default; the library and the
wasm build do not use it). Chosen over `rdkafka` because `rdkafka` wraps librdkafka: a C library
built with cmake (plus zlib/OpenSSL/SASL options) in every image, slow and fragile in a multi-arch
Docker build under emulation, and a large C surface in a process whose point is memory safety.
rskafka speaks the protocol itself on tokio; the only C left is lz4 (the write side's default
compression, compiled by the `cc` crate with the image's gcc; gzip and snappy are pure Rust). It
has no consumer groups, which this node does not use. One gap handled here: rskafka does not
expose a record batch's last offset, so a batch emptied by compaction (kept for the idempotent
producer's state) is stepped over offset by offset.

### Tests

- `cargo test --release`: golden (3169 requests), zero allocations, the feed (`tests/feed.rs`: the
  scenarios of `CatalogFeedTest`, and the whole golden catalog fed through the feed searches like the
  golden one), API parsing and rate-id unit tests.
- `./kafka-it.py`: against a **real Kafka** (its own `apache/kafka` container, unique name, free port,
  removed at the end) and the **Java node**: the Java `SyntheticPublisher` publishes the synthetic
  catalog (+ one v2-format record), both nodes bootstrap from Kafka, ~1250 requests (availability
  over every destination, dates, occupancies, rooms, mixed rooms, channels, buyers, pages, `repeat`;
  valuations of the rate ids found; destinations; 24 error cases; feed counters) must be equal byte
  for byte; then `SyntheticChange` publishes a hotel-wide stop sale (inventory event) and a new
  price snapshot, which must show up in the Rust search, and both nodes must still agree. Needs
  `mvn -q -DskipTests install -pl search-node -am` first. `ZCBE_IT_HOTELS=10,50,100,500,1000` for the
  demo's catalog.

### Image

```
docker buildx build --platform linux/amd64,linux/arm64 -t miguelperezcolom/zcbe-search-node-rust:<tag> --push ports/rust
docker run -p 8080:8080 -e ZCBE_KAFKA=kafka:9092 -e ZCBE_THREADS=2 -e ZCBE_QUEUE=64 -e ZCBE_MAX_LIMIT=100 \
  -e ZCBE_RATE_LIMIT=20 -e ZCBE_MAX_REPEAT=5 miguelperezcolom/zcbe-search-node-rust:<tag>
```

`Dockerfile`: `rust:1-bookworm` builder (per platform), `gcr.io/distroless/cc-debian12:nonroot`
runtime (no shell, non-root). Probes: `GET /health`. For the demo's Deployment, the Java
`JAVA_OPTS` map to the environment above; `-Xmx` has no counterpart (the catalog of 1660 hotels is
the snapshots' size plus small indexes).

### Both engines behind the router

`Router` (search-node) takes a second shard map with `-Dzcbe.shards.rust=<file>`: `?engine=rust`
goes to the Rust nodes, `?engine=java` or no `engine` to the default map (`/v2/destinations` too,
cached per engine; 404 for an engine without a map). The parameter is forwarded and ignored by the
nodes.

## WebAssembly (browser demo)

```
rustup target add wasm32-unknown-unknown   # Homebrew's rust has no wasm32 std; build.sh uses rustup's toolchain
./wasm/build.sh                            # -> wasm/pkg/
node wasm/test/golden.mjs                  # 300 golden requests of destination 1 through the wasm build
cd wasm && python3 -m http.server 8000     # demo: http://localhost:8000/demo/
```

Output (`wasm/pkg/`):

| file | size | |
|---|---:|---|
| `zcbe.wasm` | ~226 KB | the engine (no wasm-bindgen, no imports) |
| `zcbe.js` | 5 KB | ES module: `createEngine`, `Engine` |
| `zcbe.d.ts` | 2 KB | types |
| `destination-1.zcbb.gz` | ~666 KB | destination 1, 100 hotels (5.6 MB raw `ZCBB`, not committed) |

No wasm-bindgen: the module exports a handful of C-ABI functions over numbers, and bytes travel
through two buffers owned by the module, so neither side needs `unsafe` nor a generated glue
version to match. Timing happens in JavaScript around the calls (browsers coarsen
`performance.now()`, so per-search figures come from batches).

```js
import { createEngine } from './pkg/zcbe.js';
const engine = await createEngine();                         // fetches zcbe.wasm next to zcbe.js (or pass URL/bytes/Module)
const { hotels, destination } = await engine.loadCatalog('./pkg/destination-1.zcbb.gz');  // URL/Response/bytes; gzip detected
const page = engine.search({ destination, checkin: '2027-03-01', checkout: '2027-03-08',
                             occupancy: '2-5-9', rooms: 1, channel: 0, market: 0, limit: 10, offset: 0 });
// page = same JSON as GET /v2/hotel/available: { hotels: [...], minPrice, maxPrice, meta: {...} }
// (a query string also works: engine.search('destination=1&checkin=...'); errors: { error, status })
const b = engine.bench(2000);   // { searches, hotels, totalMs, usPerSearch, nsPerHotel, searchesPerSecond }
```

Model v3 parameters are optional (also on the HTTP node): `bookingMinute`, `client`, `clientGroup`,
`agentType`, `saleScope`, `promo`, `loyalty`, `extras` (`code:qty,...` as the Java node, or
`code:qty;...`) and `extraRooms` (mixed occupancies, the rooms after the first: `2-5;1` as the Java
node, or `adults/age.age;adults/` as the golden files; `rooms`, if given, must count every room).
`bookingDate` defaults to today (in the browser's time zone); the catalog's horizon is 2027.
`engine.searchCsv(params)` returns the result in `expected.csv` format (used by the golden test).
`bench(n, { nights = 7 })` runs n searches over the benchmark request mix after a warm-up.
