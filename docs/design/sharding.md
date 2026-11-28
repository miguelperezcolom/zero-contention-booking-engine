# Sharding by destination (phase 7)

A search reads one destination and nothing else, so the catalogue splits along destinations with
no cross-shard query: every search, valuation and catalog event concerns exactly one shard.

```
            client
              │  /v2/hotel/available?destination=D     /v2/hotel/valuation?rateId=h<hotelId>…
              ▼
           Router  ── shard map: destination → group, hotel id → destination
         ┌────┴─────┐
     group a      group b            (replicas of a group: round-robin)
   shard-0 0-17  shard-1 18-35 …     each: a search node with -Dzcbe.destinations=<its ids>
```

## Search node (`-Dzcbe.destinations`)

- Syntax: comma-separated ids and inclusive ranges (`0-17`, `3,7,20-29`); absent / `*` = all.
  `DestinationFilter` (a `BitSet`; `contains` is one bit test).
- Synthetic catalog: the node generates only the hotels of its destinations, with the ids and data
  they have in the full catalog (same seed per hotel), in parallel.
- Kafka feed, **topics partitioned by destination** (see below): the node assigns itself only the
  partitions of its destinations, so its bootstrap reads its share of the topics. `CatalogFeed`
  still drops snapshots of other destinations (several destinations share a partition) and
  remembers the hotel id, so that hotel's inventories are dropped too (not parked forever). A hotel
  it holds whose newer snapshot names a foreign destination is removed (`Catalog.without`).

## Event topics partitioned by destination

- **Key = hotel id** (compaction keeps the latest record per hotel, as before); **partition =
  destination id mod P**, chosen explicitly by the producer (`io.mateu.zcbe.core.EventPartitions`,
  shared by the backoffice's `OutboxRelay`, the `SyntheticPublisher` and the node; no hashing, no
  dependency on the Kafka client's partitioner). `P` is read from each topic's metadata by producer
  and consumer; `zcbe.kafka.partitions` (default 16) is only the count of topics created when missing.
- The outbox row carries the hotel's destination at the time of the event (Flyway `V5`), so the
  relay needs no lookup (rows written before V5: the hotel's current destination).
- Node: `-Dzcbe.destinations` → partitions `{d mod P}` of both topics (`KafkaFeed.assignment`);
  without it, every partition. Bootstrap reads each assigned partition up to its end offset at
  start. `-Dzcbe.kafka.all-partitions=true` reads everything as before (topics written by a producer
  that does not partition by destination).
- **Shard sets should follow the partitions.** With mod partitioning a contiguous range of ≥ P
  destinations touches every partition (`0-17` with P=16 reads all 16): it filters, but reads as much
  as a full node. A partition-aligned share (e.g. 1/4 = the destinations with `d mod 16` in 0–3:
  `0-3,16-19,32-35,48-51,64-67`) reads exactly 1/4. Shard counts that divide P (2, 4, 8, 16) split
  evenly; more shards than P need more partitions (a new P = recreate the topics, see
  `deploy/demo/README.md`).
- **A hotel that moves to another destination.** Its next event is a full snapshot in the new
  destination's partition, preceded by a **tombstone** (null value, key = hotel id) on both topics in
  the old one, with an event version of its own between the hotel's last event in the old
  destination and its first in the new. Without it a shard that reads only the old partition would
  keep the hotel in a destination it serves, and the old partition would keep its record forever
  (compaction is per partition). The write side detects the move with `hotel.event_destination_id`
  (destination of its last snapshot); inventory and booking events of a moved hotel become that
  snapshot (the new partition's readers have nothing to apply an inventory to).
- **Node side** (`CatalogFeed.tombstone`): remove the hotel **only if what the node holds is older
  than the tombstone**. Partitions are not ordered among themselves, so a node reading both
  partitions may see the new snapshot first (newer: tombstone ignored) or the tombstone first (hotel
  removed until the snapshot arrives, normally the same poll). Events older than a tombstone that
  arrive later (e.g. an inventory on the other topic) are stale. A tombstone without a version header
  removes the hotel. After compaction (`delete.retention.ms`, 24 h by default) the tombstone itself
  disappears; a node bootstrapping later never sees the old record.
- Removal rebuilds the catalog (`Catalog.without`, O(hotels)), and catalog indexes after the removed
  hotel shift: the node's names (`StaticInfo`) are rebuilt in the same flush, but a search that read
  the catalog just before the swap and the names just after could show other names in that one
  response. Moves are rare (a back-office edit); accepted.
- Measured (journal, "Event topics partitioned by destination", local M3 Max, 16 partitions,
  12,600-hotel catalog): full node 12,600 records / 774 MB / 1.8–1.9 s; one 25-hotel destination
  650 records / 39 MB / 0.5 s (all partitions, as before: 12,600 / 774 MB / 1.7–1.8 s); 1/4
  partition-aligned 3,275 records / 200 MB / 0.8–0.95 s; 1/4 contiguous `0-17` 12,600 / 774 MB.
- A search for a destination the node does not serve: `421 Misdirected Request`.
  `/v2/destinations` lists only the served destinations. `/v2/admin/status` reports the filter
  and, when fed, the `filtered` event count.
- **`rateId` carries the hotel id** (it carried the node-local catalog index). Both are equal in
  the full synthetic catalog, so the ports and the golden files are unaffected; for a shard or a
  Kafka-fed node the index is meaningless outside the node, the id is not. The valuation looks the
  hotel up with `Catalog.indexOf` (binary search).
- engine-core is untouched.

## Router (`io.mateu.zcbe.node.Router`)

JDK `HttpServer`, one virtual thread per exchange, one shared `java.net.http.HttpClient`
(HTTP/1.1, keep-alive pool). It reads the destination (or the `h<hotelId>` prefix of the rateId)
from the raw query without parsing anything else, forwards the request to a replica of the group
(round-robin; the next replica on a connection error; 502 if none answers) and copies status and
body back as bytes. `/v2/destinations` asks one replica of every group and concatenates the lists
in map order (cached 1 s). No state other than the shard map.

```
java -Dzcbe.port=8080 -Dzcbe.shards=shards.txt -cp search-node.jar io.mateu.zcbe.node.Router
```

### Shard map format

Plain text, one directive per line, `#` comments:

```
# group <name> <destinations> <replica base URL> [<replica base URL> ...]
group a 0-17   http://shard-0.zcbe:8080 http://shard-0b.zcbe:8080
group b 18-35  http://shard-1.zcbe:8080
group c 36-53  http://shard-2.zcbe:8080
group d 54-71  http://shard-3.zcbe:8080

# hotel ids of each destination, for valuations (the rateId carries only the hotel id):
hotels 0 0-24
hotels 1 25-124
# ... or, for the synthetic catalog, the same thing from the destination sizes (zcbe.hotels):
synthetic 25,100,400*24
```

- Every destination belongs to at most one group (checked at start); unknown destination: 404.
- Hotel ranges must not overlap. A hotel the map does not know is still valuated: the router asks
  every group in turn and returns the first answer that is not 404 (one extra hop per group; fine
  for valuations, which are rarer than searches). With a backoffice-fed catalog the write side
  would publish the hotel → destination table; not built.
- Changing the map = restarting the router (no hot reload).

### Not done / open

- Measured (journal, phase 7): the Java router adds ~1–2 ms p50 and saturates at ~3,500
  forwarded req/s on a cx23; nginx with the generated configuration
  (`-Dzcbe.router.nginx=nginx.conf`: upstream per group, `map $arg_destination`, `map` hotel id →
  group for valuations, `/v2/destinations` proxied to a Java Router that merges) adds ~0.6 ms and
  was not the limit at 3,900 req/s. Admission control in the Java router:
  `zcbe.router.maxInFlight` (256, then 503).
- One router is a single point of failure and a ceiling: run several (stateless), or route on the
  client / in the ingress with the generated nginx configuration.
- No health checks: a dead replica costs a connection error per round-robin turn.
- Rebalancing (moving a destination between groups) = start the new shard, switch the map,
  stop the old one; the catalog is immutable per node, so there is no migration protocol.
