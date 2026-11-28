# Ports of the search engine

Is Java the bottleneck? The same engine, ported to Go, Rust and C, answers the same requests on the
same data. A port is only measured once it gives **exactly** the Java results.

## Golden data

```
mvn -q clean install -pl engine-core,engine-datagen,engine-bench -DskipTests
java -cp engine-bench/target/benchmarks.jar io.mateu.zcbe.bench.GoldenExport ports/golden
```

Generates (not committed, ~75 MB) the benchmark catalog (destinations of 10, 100 and 1000 hotels):

- `catalog/index.csv`: `hotelIndex,hotelId,destinationId,file`, in catalog order;
- `catalog/hotel-<id>.zcbs`: binary snapshots, format of `engine-core/.../SnapshotCodec.java`;
- `requests.csv`: 900 requests (`days` are epoch days, child ages separated by `;`);
- `expected.csv`: the cheapest option of every available hotel per request, in catalog order.

## What a port contains

Each port lives in its own folder (`ports/go`, `ports/rust`, `ports/c`) and has:

1. **snapshot decoder** for `ZCBS` (and `ZCBI` inventory events);
2. **search** with the same rules as `engine-core` (`SearchEngine`, `Rules`): same discards, same
   pruning, same integer money, same tie-breaks: results equal to `expected.csv`;
3. **golden test**: load the catalog, run every request, diff against `expected.csv`;
4. **benchmark** with the same methodology as `engine-bench` (warm-up, latency per destination
   size and nights=7, 2 adults; searches/s per core), results in `docs/results/JOURNAL.md`;
5. **HTTP**: the same `/v2/hotel/available` endpoint as `search-node` (pagination, 503 on overload);
6. **events**: consume snapshots and inventory events (Kafka, see phase 4) and swap the catalog
   without locks on the search path.

The interesting part for the article is not only the speed but the cost: lines of code, how
readable the hot path stays, and what each language made easy or hard.
