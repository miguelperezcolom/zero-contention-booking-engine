# Rust port

The search engine of `engine-core` (model v3, docs/design/model-v3.md) in Rust: same binary snapshots
(`ZCBS` format 2), same rules, same integer money, same pruning and tie-breaks, **same results as Java
on all 1169 golden requests** (900 RequestMix + 269 edge cases, the v3 ones in destinations 110-115).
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
| `src/catalog.rs` | immutable catalog + destination index; `CatalogRef` = `ArcSwap<Catalog>` | `Catalog`, `CatalogRef` |
| `src/engine.rs`, `src/rules.rs` | the search (hot path) | `SearchEngine`, `Rules`, `Bits` |
| `src/request.rs`, `src/result.rs` | caller-owned request (+ fixed-size scratch) and result | `SearchRequest`, `SearchResult` |
| `src/mix.rs` | benchmark request mix, bit-exact `SplittableRandom` | `RequestMix` |
| `src/api.rs`, `src/bin/node.rs` | `/v2/hotel/available` + `/v2/destinations` over HTTP | `SearchNode`, `Query`, `JsonWriter` |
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

```
cargo run --release --bin node -- --port 8080 --threads 1 --queue 128
curl 'localhost:8080/v2/hotel/available?destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-5-9&limit=5'
./http-bench.sh 18181 1                   # vegeta ladder (needs vegeta), 10 s per rate
```

Same parameters and pagination as the Java node (`limit` 1..1000, default 50, `offset`, cheapest
total first, every hotel evaluated). Same shape: one IO thread (tokio current-thread runtime +
hyper http1, the role of the JDK HttpServer dispatcher) and a fixed pool of search threads behind a
bounded queue; when the queue is full the IO thread answers **503** with `Retry-After: 1`
without searching. Dependencies: `hyper`, `hyper-util`, `http-body-util`, `tokio` (rt, net, sync)
behind the default `node` feature. Chosen over a hand-written std server because a per-request
bounded queue with keep-alive connections needs an event loop; over axum because routing two
paths does not need a framework.

Differences: hotel, plan and destination names and stars are not in the snapshots (they come from
the Java data generator), so the node writes generic labels (`Hotel <id>`, `Plan <p>`); the
valuation endpoint is not ported.

**Events (phase 4) are not consumed yet.** The catalog is already an immutable value behind an
`ArcSwap` (`CatalogRef`): a consumer would decode `ZCBS`/`ZCBI` (`codec::decode`,
`codec::decode_inventory`, `HotelSnapshot::with_inventory`, which shares every contract array), build
the next catalog with `Catalog::with_hotel` and `swap` it; searches keep the catalog they loaded and
never lock.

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
`agentType`, `saleScope`, `promo`, `loyalty`, `extras` (`code:qty;...`) and `extraRooms` (mixed
occupancies, rooms after the first as `adults/age.age;adults/`; `rooms` is then ignored).
`bookingDate` defaults to today (in the browser's time zone); the catalog's horizon is 2027.
`engine.searchCsv(params)` returns the result in `expected.csv` format (used by the golden test).
`bench(n, { nights = 7 })` runs n searches over the benchmark request mix after a warm-up.
