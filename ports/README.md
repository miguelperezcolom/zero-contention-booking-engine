# Ports of the search engine

Is Java the bottleneck? The same engine, ported to Go, Rust and C, answers the same requests on the
same data. A port is only measured once it gives **exactly** the Java results.

## Golden data

```
mvn -q clean install -pl engine-core,engine-datagen,engine-bench -DskipTests
java -cp engine-bench/target/benchmarks.jar io.mateu.zcbe.bench.GoldenExport ports/golden
```

Generates (not committed, ~75 MB) the benchmark catalog (destinations of 10, 100 and 1000 hotels)
followed by the hand-built edge cases below:

- `catalog/index.csv`: `hotelIndex,hotelId,destinationId,file`, in catalog order;
- `catalog/hotel-<id>.zcbs`: binary snapshots, format of `engine-core/.../SnapshotCodec.java`;
- `requests.csv`: 900 `RequestMix` requests (ids 0-899), then 143 edge-case requests (ids 900-1042)
  (`days` are epoch days, child ages separated by `;`);
- `expected.csv`: the cheapest option of every available hotel per request, in catalog order
  (212,107 lines for the first 900 requests, unchanged, plus 134 for the edge cases).

### Edge cases

The synthetic catalog does not exercise some rules: a port could break them and still match all
900 `RequestMix` requests. `engine-bench/.../GoldenEdgeCases.java` adds 10 hand-built hotels (ids
1000001-1000010, each alone in destination 100-109) and 143 targeted requests, in the same files,
after the synthetic ones. Each hotel is built so that the rule changes the answer: a cheap option
the rule must discard (the answer moves to a dearer room or plan, or disappears) or prices chosen
so the rule moves the total by at least one cent.

| destination | rule |
|---:|---|
| 100 | free nights, ties go to the **latest** night: equal nights, then a combinable 10 % on part of the stay |
| 101 | free nights: two cheapest nights tied, a fixed per-night discount on one of them, a cheaper night outside the offer's travel window |
| 102 | packages with rhythm `WEEKDAYS` (one per weekday, 2^k euros: the total spells the weekdays), every arrival weekday and lengths 1-14; arrival/last-night packages, date windows |
| 103 | per-night percent offers rounded **half up** at 10⁻⁴ cent: per-person factors make fractional nights; prices chosen so the roundings × nights × rooms (2-9) cross a cent |
| 104 | restrictions: CTD on the departure day (and on the horizon's last day), CTA, min/max LOS on arrival, LOS mask (1-8 only), min/max stay-through, min advance (release, per night), max advance (arrival only), closed channels (incl. channel 40), closed; stays outside the horizon |
| 105 | NET vs COMMISSIONABLE, markup per channel (bp half up + fixed per room and stay; none for channels ≥ 16), ties keep the lower plan, market/channel masks, sell window (end exclusive) |
| 106 | inventory: allotment vs rooms 1-9, free sale with 0 units, on request (flag), hotel and room stop sales, a night without units, mixed modes |
| 107 | guests: infants (not counted for occupancy, infant %), child bands oldest first, 12+ and 17 as adults, allowed-occupancy mask, min adults, occupancy table with extra adults, tourist tax (payers from 12, 7-night cap, × rooms) |
| 108 | offers: early booking / last minute at the boundary days, long stay min/max nights, booking window, channel and board scopes, best single vs combinable cascade, per-stay amount above the stay (clamped to 0), arrival in the past |
| 109 | stays of 28-60 nights across the 28-day price-bound blocks, rooms not for sale on some nights, last night of the horizon |

### Random section (oracle-certified)

Last come 110 random hotels (`engine-core/.../RandomHotels.java`, ids 900001-900110, destinations
900 and 901) and 2,000 random requests (a quarter with mixed occupancies, some for the other
destination): every feature of the model mixed, horizons past 64 days, stays across the horizon
edges, same-day and late bookings, hotels with identical prices everywhere (ties), one unit per
line (rooms of a booking that collide). These are the scenarios on which
`FastPathAgainstOracleTest` checks the Java engine against a slow, plain oracle, so a port that
matches them matches the oracle too. The lines before stay byte-identical (3,169 requests,
235,076 expected lines in all).

It caught a real bug (2026-12-05), in Java and in the three ports: the lower bound that prunes
options with offers could end above the true price (per-night percent discounts round half up;
free nights truncated their share), so a tied or slightly cheaper option was skipped. With the
fix reverted, 81 lines of the random section change (e.g. board 2 instead of 0 at the same
price) and `go test ./golden/` fails on them.

Each of the three rules no port caught before was checked by mutating the Java engine and
regenerating (the 900 synthetic requests never change):

| mutation of `Rules` | edge-case requests that change |
|---|---|
| free nights ties go to the earliest night (`<` instead of `<=`) | 9 (destinations 100-101) |
| weekday off by one (`epochDay + 4` / `epochDay + 2`) | 12 / 13 (destination 102) |
| per-night percent truncated instead of half up | 10 (destination 103, +1 cent each) |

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
