# C port of the search engine

C11, no dependencies beyond libc and pthreads (clang or gcc; macOS and Linux). It loads the golden
catalog (`ports/golden`, see `ports/README.md`) and gives exactly the Java results, model v3
(`docs/design/model-v3.md`): audience (client, group, agent type, sale scope, 256 markets, sell window
in minutes), inventory pools and lines, positional prices and per-plan child bands, offers with
conditions, several benefits and upgrades, optional extras, markup limits, plan currency and VAT,
and mixed occupancies (rooms with different occupancies in one request).

```
cd ports/c
make test     # golden 1169/1169 + decoder fuzz + reclamation stress; then ASan+UBSan, then TSan
make bench    # the benchmark: ONE reproducible command (-O3 -march=native, 1 thread)
make server && ./build/server ../golden --port 28931 --threads 1 --queue 128
PORT=28931 ./http/run-vegeta.sh /tmp/vegeta-c     # HTTP load, if vegeta is installed
make loc      # lines of code per file
```

Golden data first (from the repository root):
`mvn -q clean install -pl engine-core,engine-datagen,engine-bench -DskipTests && java -cp engine-bench/target/benchmarks.jar io.mateu.zcbe.bench.GoldenExport ports/golden`.

## Files

| file | what | Java counterpart |
|---|---|---|
| `src/zcbe.h` | types, packed layout constants, API | `HotelSnapshot` fields, `Limits` |
| `src/codec.c` | ZCBS / ZCBI decoder + **validation**, inventory copy-on-write | `SnapshotCodec`, `HotelSnapshot(In)`, `withInventory` |
| `src/search.c` | the hot path: rules, pruning, money, tie-breaks; mixed occupancies | `SearchEngine`, `Rules`, `Bits`, `Valuator.valuate` |
| `src/catalog.c` | immutable catalog, atomic publication, **epoch reclamation** | `Catalog`, `CatalogRef` (+ the GC) |
| `src/server.c` | `/v2/hotel/available`, `/v2/destinations` over kqueue/epoll | `SearchNode`, `Query`, `JsonWriter` |
| `src/test_golden.c` | 1169 requests vs `expected.csv`, byte for byte | `GoldenExport` |
| `src/test_fuzz.c` | mutated snapshots / inventory events: reject or search safely | — |
| `src/test_reclaim.c` | readers search while a writer swaps catalogs and frees old ones | — |
| `src/bench.c` | latency per search, `SplittableRandom` + `RequestMix` ported bit for bit | `SearchBenchmark`, `RequestMix` |

## Design notes

**Untrusted input.** The decoder makes two passes: the first only measures (every array length is
checked against the bytes left), the second copies into one 64-byte aligned block per snapshot
(contract) plus one for the inventory. `validate()` then checks every offset, dictionary index and
value range the search relies on (the layout invariants of `HotelSnapshot`, the ranges of
`HotelSnapshotBuilder`, a lower bound of −MAX_PRICE on price slots, `offStay ≥ 1` for free nights),
so the hot path has no bounds checks and no int64 product can overflow (the bound analysis is in
the comment above `validate()`; the tightest product is `bound × wMain × keepBp ≤ 5.5·10¹⁸`).
Trailing bytes are rejected (Java ignores them). The fuzz test runs ~25,000 mutations per
`make test`, also under ASan+UBSan.

**Integer arithmetic.** `int64_t` where Java uses `long`; Java `int` expressions that could wrap
(epoch-day differences, `offset + limit`, query numbers) are bounded at the input instead, because
signed overflow is undefined in C. Amounts a valid snapshot cannot bound (exchange rate, markup,
VAT, the sum of the rooms of a mixed booking) use wrapping helpers (`wadd`, `wmul`: Java's `long`
wraps the same way). Integer division truncates toward zero in both languages; `toCents` is a
floor division in Java (`Math.floorDiv`) and in C.

**Requests.** `zc_request_init` before the first use, `zc_request_free` at the end: `zc_request_room`
(mixed occupancies) allocates the per-room requests and the scratch once, while the request is
built, as Java's `SearchRequest.room` does; searches never allocate.

**Publication and reclamation.** `zc_ref` holds `_Atomic(zc_catalog *)`; readers do
`slot = epoch; c = load(current)` before a search and `slot = 0` after (one store and one load per
search, each reader slot on its own cache line). The single writer exchanges the pointer, bumps the
epoch and frees a retired catalog once every reader slot is 0 or newer than its retirement epoch
(the argument is in `catalog.c`). Snapshots are shared by catalogs and contract blocks by
inventory-only copies: reference counts touched only by the writer. Java gets all of this from the
GC; in C it is ~100 lines and the part that most needs a stress test (`test_reclaim` under ASan,
whose use-after-free detection is exactly the failure mode, and under TSan). A reader that stalls
inside a search only delays freeing; it never blocks other readers or the writer.

**HTTP.** One event-loop thread (kqueue on macOS, epoll on Linux, one-shot arming) reads requests;
a fixed pool of workers searches and writes; between them a bounded queue (128): when full, the
event loop answers 503 at once (`Retry-After: 1`), as the Java node does. Snapshots carry no
names, so responses have ids and generic room/board codes but no hotel/plan names or stars (the
Java node takes them from the synthetic generator): bodies are ~20 % smaller.

## Benchmark

`make bench` builds `-O3 -march=native` and runs, on one thread, destinations of 10, 100 and 1000
hotels, 7 nights, 2 adults (and 2 adults + 2 children), cycling over 4096 requests per scenario
generated with the same seeds as `engine-bench` (the generator is checked against `requests.csv`
at start-up). Warm-up 5 × 1 s, measurement 5 × 2 s, every search timed (like JMH SampleTime):
mean, p50, p99 and searches/s. The `allocs` column is the change in heap blocks across the
measurement (macOS `malloc_zone_statistics`): 0. `uptime` is printed before and after: results
taken with other benchmarks running on the machine are not comparable.
