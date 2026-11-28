# easytravelapi v2: draft (hotel availability)

Draft implemented by `search-node`. It evolves easytravelapi v1 with lessons from this engine; the
plan is to move it to the easytravelapi repository once settled.

## Changes from v1

| v1 | v2 | why |
|---|---|---|
| amounts as `double` | `{"cents": 12345, "amount": 123.45, "currency": "EUR"}` | exact money; `amount` is display only, rendered from cents |
| dates as `int` YYYYMMDD | ISO-8601 `yyyy-mm-dd` | standard, unambiguous |
| auth token in the path | `Authorization` header (ignored by the demo) | tokens do not belong in URLs/logs |
| `statusCode`/`msg` in the body | HTTP status + `{"error": "..."}` | standard |
| `bestDeal` = price only | `bestDeal` = room, board, total, offer and an opaque `rateId` | the result can be acted upon directly |
| `pricedetails` by hotel + dates | `valuation?rateId=` | stateless; re-validated against current data |
| — | `meta`: hotels evaluated/available, compute time | observability; feeds the demo |

## Endpoints

### `GET /v2/destinations`
```json
{"destinations":[{"id":0,"name":"Bahía Lumen","hotels":10}],"firstDate":"2027-01-01","lastDate":"2027-12-31"}
```

### `GET /v2/hotel/available`
| parameter | example | notes |
|---|---|---|
| `destination` | `2` | destination id |
| `checkin`, `checkout` | `2027-07-10`, `2027-07-17` | 1..60 nights |
| `occupancy` | `2-5-9` | one room: adults, then child ages |
| `bookingDate` | `2027-03-01` | optional, defaults to today; drives release and early booking |
| `repeat` | `5` | optional, node extension for measuring (capped by `zcbe.maxRepeat`, default 1): runs the same search N times; `meta.computeNanos` is the first run, `meta.warmComputeNanos` the median of the others (hot CPU caches) |

```json
{"hotels":[{"hotelId":123,"hotelName":"Hotel Brisa Dorada","stars":4,
  "bestDeal":{"rateId":"h123.r1.b0.20644.7.20513.2.5","roomId":"DBL","roomName":"Double",
    "boardId":"SA","boardName":"Room only",
    "total":{"cents":81900,"amount":819.00,"currency":"EUR"},
    "offer":{"type":"EARLY_BOOKING","discountBp":1000}}}],
 "minPrice":{...},"maxPrice":{...},
 "meta":{"hotelsEvaluated":100,"hotelsAvailable":74,"computeNanos":18400}}
```
One entry per available hotel: its cheapest option. Not sorted (clients sort).

### `GET /v2/hotel/valuation?rateId=...`
Night-by-night breakdown (the engine's valuation grid). Its `total` equals the `bestDeal.total`
the `rateId` came from, as long as the data has not changed; otherwise `409`.
```json
{"rateId":"...","hotelId":123,"hotelName":"...","roomId":"DBL","roomName":"Double","boardId":"SA",
 "boardName":"Room only","extraAdults":0,"offer":null,
 "nights":[{"date":"2027-07-10","base":{...},"extraAdultsAmount":{...},"children":{...},"offer":{...},"nightTotal":{...}}],
 "total":{...}}
```
Per-night amounts are rounded one by one for display; `total` is rounded once from the exact sum,
so the nights may differ from it by a cent.

## Pending for v2
- Multi-room: `occupancy` repeated (`2x` identical rooms first, mixed rooms later).
- `rates` (all options of one hotel), booking (`PUT /v2/hotel/booking`, phase 5).
- OpenAPI 3 document generated from this draft.
