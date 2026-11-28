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
- Kafka feed: `CatalogFeed` drops snapshots of other destinations and remembers the hotel id, so
  that hotel's inventories are dropped too (not parked forever). The node still **reads** every
  record of the topics: the topics are keyed by hotel and not partitioned by destination, so the
  bootstrap time does not shrink with the share (see the journal, phase 7, experiment c).
  A hotel that moves to a foreign destination is dropped from the feed and its last state stays in
  the catalog, unreachable (its destination is not served here). Moving it out properly needs a
  `Catalog.without` in engine-core; not needed for the benchmark, left out.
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
