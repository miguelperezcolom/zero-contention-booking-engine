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
| `rooms` | `2` | optional, default 1: identical rooms, each with `occupancy` |
| `extraRooms` | `2-5;1` | optional (model v3): rooms after the first with **other** occupancies, `;`-separated, each as `occupancy`; the whole booking goes in one tariff and board, each room gets its room type; `rooms`, if given, must count them all |
| `channel`, `market` | `0`, `34` | optional, default 0; markets 0..255 |
| `client`, `clientGroup`, `agentType`, `saleScope` | `42`, `7`, `3`, `1` | optional (model v3): the buyer; tariffs and offers restricted to an audience only show for it |
| `promo` | `9` | optional (model v3): promo code (as its id) for offers that require one |
| `loyalty` | `2` | optional (model v3): loyalty tier (0 = not a member) |
| `extras` | `3:1,5:2` | optional (model v3): optional extras (code:quantity) asked for; options that cannot provide them are not answered |
| `repeat` | `5` | optional, node extension for measuring (capped by `zcbe.maxRepeat`, default 1): runs the same search N times; `meta.computeNanos` is the first run, `meta.warmComputeNanos` the median of the others (hot CPU caches) |

```json
{"hotels":[{"hotelId":123,"hotelName":"Hotel Brisa Dorada","stars":4,
  "bestDeal":{"rateId":"h123.p0.r1.b0.20644.7.20513.1.0.0.2.5","roomId":"DBL","roomName":"Double",
    "boardId":"SA","boardName":"Room only",
    "total":{"cents":81900,"amount":819.00,"currency":"EUR"},
    "offer":{"type":"EARLY_BOOKING","discountBp":1000}}}],
 "minPrice":{...},"maxPrice":{...},
 "meta":{"hotelsEvaluated":100,"hotelsAvailable":74,"computeNanos":18400}}
```
One entry per available hotel: its cheapest option. Not sorted (clients sort).

Model v3 additions to `bestDeal`: `pricedRoomId` / `pricedBoardId` when an upgrade offer sells a
better room or board than the one priced; for a booking with `extraRooms`, `rooms` lists each
room (`roomId`, `roomName`, `boardId`, `pricedRoomId`) and there is no `rateId` yet (a mixed
booking cannot be re-valuated or booked by rate id).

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

`rateId` = `h<hotelId>.p<plan>.r<room>.b<board>.<checkin>.<nights>.<bookingDay>.<rooms>.<channel>.<market>.<adults>[.<childAge>]*`
then, only if the search had any, the model v3 conditions: `~c<client>.g<clientGroup>.t<agentType>.s<saleScope>.p<promo>.l<loyalty>.x<extra>-<qty>`
(non-zero parts only), so a valuation or a prebook prices for the same buyer
(days as epoch days; plan / room / board are indexes in the hotel's snapshot, room and board as
priced). Opaque to clients;
it carries the hotel **id**, so any search node and the write side resolve it the same way.

## Booking (phase 5, write side) — TEST bookings only

Served by the **backoffice** (the write side), not by the search nodes: the search stays eventual
and lock-free, strong consistency lives here (row locks in PostgreSQL, a saga on EventConductor).
The demo website reaches it under `/api/booking/*`.

**These are test bookings.** The hotels are fictional, nothing is reserved, nothing is charged, no
email is ever sent. Every response (errors included) carries
`"test": true` and `"notice": "Demo only — fictional hotels, test bookings. Nothing is reserved and nothing is charged."`;
booking references read `TEST-XXXXXX`. There is no payment data in the API at all.

### `POST /v2/hotel/prebook`
`{"rateId": "...", "expectedTotalCents": 81900}` (`expectedTotalCents` optional: the total the client saw).

Revalidates the option with the same engine (`Valuator` on the hotel's current contract) — prices,
restrictions, stop sales, closures — and **holds** the units for 15 minutes: per-night row locks, `sold + held + rooms ≤ allotment`
on every allotment night (free sale: not checked; on request: not checked, the booking then waits
for the hotel). The search nodes stop offering the units within milliseconds of the commit.
```json
{"test":true,"notice":"Demo only — ...","holdId":"6f0c…","status":"HELD","expiresAt":"2026-11-28T20:50:17Z","holdSeconds":900,
 "priceChanged":true,"previousTotal":{...},"hotelId":5,"hotelName":"...","planId":1,"planName":"...","roomId":"DBL","roomName":"Double",
 "boardId":"SA","boardName":"Room only","checkin":"2027-05-11","checkout":"2027-05-14","rooms":1,"occupancy":"2",
 "onRequest":false,"cancellation":[{"deadlineFrom":"ARRIVAL","days":7,"basis":"PERCENT","value":5000}],"refundable":true,
 "net":{...},"selling":{...},"tax":{...},"total":{...}}
```
`priceChanged: true` = the price differs from `expectedTotalCents`; the hold is at the new price.
Errors: `400` malformed rateId, `404` unknown hotel, `409` no longer available / sold out.

### `POST /v2/hotel/release`
`{"holdId": "..."}` gives the hold back before it expires.

### `POST /v2/hotel/book`
`{"holdId": "...", "holder": {"name": "Jane Doe", "email": "jane@example.com"}}` → `202`
`{"test":true,"notice":"...","bookingId":"TEST-7F3K9Q","status":"BOOKING",...}`.

The holder is fictional: letters only for the name; the email is optional and must be an example
address (`example.com`, `example.org`, `example.net` or `*.test`); it is never contacted. Starts the
booking saga (EventConductor): confirm the hold (held → sold), charge (**simulated**), store the
confirmation (never sent). A failure compensates: units released, booking `FAILED`. A holder name
containing `decline` makes the simulated charge fail (to see the compensation). Errors: `400` holder,
`404` unknown hold, `409` not bookable, `410` hold expired, `503` saga engine not configured.

### `GET /v2/hotel/booking?bookingId=TEST-7F3K9Q` (or `?holdId=`)
The booking as above plus `status` (`HELD`, `EXPIRED`, `BOOKING`, `PENDING_HOTEL`, `CONFIRMED`,
`FAILED`, `REJECTED`, `CANCELLED`), `sagaState`, `failureReason`, `holder`, `confirmation` (the stored
text, with the notice), and after a cancellation `cancellationFee` and `refund`.

### `POST /v2/hotel/cancel`
`{"bookingId": "TEST-7F3K9Q"}` cancels a `CONFIRMED` booking: applies the plan's cancellation tiers
(deadline relative to arrival / booking / a date; penalty nights, percent, flat or full; the largest
applicable tier, on the price before tourist tax), releases the units, and answers the booking with
`cancellationFee` and `refund` (simulated). Idempotent. `409` if the booking is not confirmed.

## Pending for v2
- Mixed-occupancy bookings: a rate id per booking (rooms and their occupancies) for valuation and prebook.
- `rates` (all options of one hotel).
- OpenAPI 3 document generated from this draft.
