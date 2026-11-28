# Model v2: complete contracts on a zero-contention read model

v1 proved the thesis on a deliberately small model. v2 makes the contract model as complete as a
production booking engine needs, so that the numbers are honest. This document is the
specification: the engine, the projection, the synthetic generator and the tests follow it.

## 1. Request

| field | notes |
|---|---|
| destination, check-in, nights (1..60), booking day | as v1 |
| rooms `N` | `N` identical rooms with the same occupancy (mixed occupancies: later) |
| adults, child ages | per room |
| channel `c`, market `m` | 0..63 each; select rate plans, closings and markup |

## 2. Guests
Per hotel, each child age is classified once: **infant** (age ≤ `infantMaxAge`), **child** of age
band `k` (contiguous bands from `infantMaxAge + 1`), or **adult** (older than the last band).
`A` adults, `C` children, `I` infants per room.

## 3. Rooms: occupancy and inventory
Occupancy, per room type: `minAdults ≤ A ≤ maxAdults`, `C ≤ maxChildren`, `I ≤ maxInfants`,
`minOccupancy ≤ A + C ≤ maxOccupancy` (infants do not count), and, when the room defines an
allowed-combinations mask, bit `8·A + C` must be set.

Inventory is **shared by all rate plans** of a room type, per night:
- hotel stop sales and room stop sales close the night;
- mode **allotment** (needs `allotment ≥ N`), **free sale** (always available) or
  **on request** (available, the result is flagged *on request*).

## 4. Rate plans
A hotel has `P` rate plans. Each one has:
- the channels and markets it is sold to (bitmasks) and a **sell window** on the booking day;
- a **pricing mode** (§5), a **commercial model** (§9) and a **cancellation policy** (§11);
- its own **restrictions** (§6) and **prices** (§5) per room type and day.

Derived plans ("non-refundable = flexible − 10 %", with floor and ceiling) are a write-model
concept: the projection materialises them, the engine only sees plans.

## 5. Prices: three modes, one formula
Prices are **dictionary-encoded**: per plan × room × day the snapshot stores a `short` index into
the plan's **tariff table**; a tariff holds, per board, a small vector of *slots*. Contracts price
by season and weekday, so tables are small; daily dynamic prices just make the table longer.

For a request, the engine computes once per (plan, room) a weight vector `W` in basis points;
the price of a night on board `b` is `Σ W[k] · slot[k]` (units of 10⁻⁴ cent):

| mode | slots per board | weights |
|---|---|---|
| **per room** | 0 room rate (covers `includedAdults`), 1 extra adult | `W0 = 1`, `W1 = extraAdults + Σ childPct(band)` |
| **per person** | 0 price per adult | `W0 = Σ adultFactor(position) + Σ childFactor(band, position) + I·infantFactor`; one adult alone uses the single-use factor |
| **occupancy table** | 0..4 price for 1..5 adults, 5 extra adult, 6.. price per child per band | one-hot on `min(A,5)`, `(A−5)⁺` on slot 5, one per child on its band |

A board is **not for sale** on a night when its main slot (per room: 0, per person: 0, table: the
`min(A,5)` slot) is ≤ 0. Board supplements over a base board are a write-model concept the
projection resolves into full per-board slots (or into packages, §7, when they depend on rhythm).

## 6. Restrictions
Per plan × room × day the snapshot stores a `short` index into a hotel-wide **restriction-set
table** (also dictionary-encoded). A set has:

| field | checked on | rule |
|---|---|---|
| closed | every night | closed |
| closed channels (mask) | every night | closed for channel `c` |
| closed to arrival | arrival night | |
| closed to departure | departure day | |
| min / max LOS on arrival | arrival night | `min ≤ n ≤ max` (0 = no max) |
| LOS not available (mask of 1..8) | arrival night | bit `n−1` clear |
| min / max stay through | every night | `min ≤ n ≤ max` |
| min advance (release) | every night `i` | `lead + i ≥ minAdvance` |
| max advance | arrival night | `lead ≤ maxAdvance` (0 = no max) |

## 7. Packages (mandatory supplements)
Per hotel list. Each package applies to plans / rooms / boards (masks), to nights in a date window,
with a **posting rhythm** (every night, arrival night, last night, given weekdays) and a
**calculation rule**: amount per room, per adult, per child, plus a flat amount per stay.
Packages are **not discounted by offers**. Typical uses: gala dinners, board supplements by rhythm,
resort fees. Their total for a stay does not depend on the night prices, so it is computed once
per (plan, board) per request, outside the night loop.

## 8. Offers
Per hotel list. Conditions: plans / rooms / boards / channels (masks), **booking window**
(booking day), **travel window** (nights), min/max nights, min advance (early booking), max
advance (last minute). Effects, applied **only to the nights inside the travel window** and only
to accommodation (not packages):
- **percent**: each night minus `bp`;
- **free nights**: stay `S` pay `P`, repeatable: `⌊nightsInWindow / S⌋ · (S − P)` nights free,
  **the cheapest ones** (ties: the latest);
- **fixed** amount per night, or per stay.

Combination: an offer is *combinable* or not. The engine evaluates every eligible non-combinable
offer alone and, separately, **all eligible combinable offers in cascade** (multiplicatively, by
priority); the cheapest outcome wins. Labels (early booking, long stay, last minute, free nights)
are descriptive only.

Hot-path cost: an upper bound of the possible discount is known per request; a candidate whose
undiscounted total times `(1 − bound)` cannot beat the best so far skips offer evaluation.

## 9. Commercial model, markup and ranking
- **net** plans: price = cost; selling price = net + markup (`bp` + fixed per stay), resolved per
  plan and channel (hierarchy global → destination → hotel → plan, flattened by the projection);
- **commissionable** plans: price = retail; the commission (`bp`) is informative.

The cheapest option per hotel is chosen by **selling price before taxes**. Ties: lower plan,
room, board.

## 10. Taxes
Tourist tax per adult (from `taxMinAge`) and night, capped at `taxMaxNights`, per room. It does
not change the ranking, so it is computed for the winner only. Prices are tax-inclusive otherwise.

## 11. Cancellation
Per plan, tiers: deadline relative to arrival, to booking or absolute; penalty basis nights,
percent, flat amount or full stay. Returned with the valuation; the search result carries a
*refundable* flag.

## 12. Money and rounding
Night prices and offers in 10⁻⁴ cent (`long`); percent offers round at 10⁻⁴ cent per step. The net
total is rounded to cents **once**; markup and tourist tax are separate amounts, each rounded once.
Limits keep every intermediate value inside a `long`.

## 13. Hot path, per hotel
1. horizon and hotel stop sales; classify guests; eligible offers and their night ranges;
2. per room: occupancy rules, inventory and room stop sales over the nights (shared by plans);
3. per plan: channel, market, sell window; markup; package totals per board;
4. per (plan, room): restrictions over the nights (dictionary lookups); weights;
5. per board: one pass over the nights summing `Σ W·slot` of the night's tariff;
6. offers only for candidates that can still win; markup; keep the cheapest;
7. winner only: round, tourist tax, flags.

No allocation, no locks, no maps; scratch buffers live in the caller-owned request.
