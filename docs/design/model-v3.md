# Model v3: a contract model at least as rich as a large chain's

v2 made the contract model complete enough for honest numbers. v3 raises the bar: the model must be
a **superset** of the contracting model a large hotel chain runs in production (tour-operator and
agency contracts, shared allotments, positional pax pricing, offers with several benefits), so that
any performance comparison is like for like. This document is the specification; v2 stays valid and
every v2 concept is a special case of a v3 one (§16).

Rule of the design, unchanged: **whatever can be resolved when a tariff is published is resolved
by the projection**, so the engine only sees integers, masks and dictionary indexes. A feature
belongs in the engine only if its outcome depends on the request.

## 1. Request

| field | notes |
|---|---|
| destination, check-in, nights (1..60) | as v2 |
| booking instant | v2 had a booking day; v3 uses **minutes since epoch** (sell windows have a time) |
| rooms | **a list** of rooms, each with its adults and child ages (mixed occupancies). `N` identical rooms is the common case and keeps the v2 fast path |
| buyer | client id (agency or tour operator, optional), client group (optional), agent type, sale scope, channel |
| market | country of origin (ISO code) |
| loyalty | loyalty tier (optional) |
| promo code | optional |
| extras | optional extras asked for (e.g. a cot), by code and quantity |

The request is resolved **once per destination chunk** into indexes before any hotel is walked:
client → client index (§4), country → market index, promo code → promo index, loyalty tier →
bit. Unknown values map to "none", never to an error.

## 2. Guests
As v2 (infant, child by band, adult), with two additions:
- bands are defined **per plan** (a plan may override the hotel's bands);
- each guest also gets a **position** within its type in the room (1st adult, 2nd adult, … 1st
  child, 2nd child), counted in the order adults first, then children from oldest to youngest. Prices
  (§6) and some offers (§9) depend on the position.

## 3. Rooms, uses and occupancy
A room type keeps the v2 occupancy rules. v3 adds **uses**: a *use* is a named set of allowed
`(adults, children)` combinations of a room type (e.g. *single use* of a double = `{(1,0)}`, *all
uses* = every combination). A use is a 64-bit mask over `8·A + C`, as v2's allowed-combinations
mask. A room request matches a use when its bit is set.

Uses matter in three places: inventory is allotted per (room, use) (§5), a price table can depend on
the use (single-use price, §6) and offers can be restricted to a use (§9).

## 4. Who can buy: audience
v2 selected plans by two 64-bit masks (channel, market). A chain sells contracts to thousands of
clients, so v3 gives every plan an **audience**:

| field | rule |
|---|---|
| client | **any**, or one client index, or a client-group index |
| agent types | mask (agency, tour operator, direct, …) |
| sale scopes | mask |
| channels, markets | masks, as v2 |
| sell window | from / to, in minutes |

Clients and countries are dictionary-encoded **per destination chunk**: only the clients that own a
plan in that destination get an index, so the dictionary stays small, and the client of a request is
looked up once per request, not per hotel. A plan with a client index is visible only to that
client; a plan with *any* is visible to everyone who passes the masks.

## 5. Inventory: pools
v2 had one inventory line per room type, shared by all plans. v3 has **pools**:

- a hotel has `K` pools; **pool 0 is the house** (the hotel's own inventory, v2's behaviour);
- every plan consumes from exactly one pool (its contract's allotment, or the house);
- a pool is split into **distributions**: per (room, use) and night,
  - `units` (allotted rooms), `max` (ceiling allowed with overbooking; ≥ `units`),
    `guaranteed` (informative: contract guarantee), `beds` (informative),
  - mode: allotment, free sale, on request (as v2),
  - optional **fallback**: another (room, use) of the same pool to consume when this one is
    exhausted (a *base room*);
- a pool may be **shared** by several plans; a plan may be limited to a **share** (percent) of the
  pool's units;
- a pool may be flagged **bound to the house**: its units are only sellable while the house also
  has the room, and a booking consumes both (Decisions, 2);
- `max` bounds what the write model accepts as `units`; the engine sells `units` (Decisions, 1).

Hot path: per (pool, room, use) the snapshot holds the nightly units in one `short[]`; the check
is `min over nights ≥ N` as in v2, done once per (pool, room, use) and shared by every plan of the
pool. Fallbacks are tried only when the first line fails.

## 6. Prices: one positional formula
v2's three modes are kept. v3 adds a fourth, **positional**, that covers per-unit and per-person
contracts with supplements and reductions by position, person type, age band and board, given as
amounts or as percentages:

| slots per board | meaning |
|---|---|
| 0 | unit price of the room (0 if the contract prices per person) |
| 1 + p | adult in position `p` (1..`P`) |
| 1 + P + (b·Q + q) | child of band `b` in position `q` (1..`Q`) |
| last | infant |

and, per (plan, room, use), a **use override**: a use may replace slot 0 (e.g. a single-use unit
price). The weight vector is one-hot over the occupied positions, so the price of a night is still
`Σ W[k] · slot[k]`.

**Percentages never reach the engine.** A contract says "2nd adult −20 %", "child 2–11 −50 % of
the adult", "half board +15 € per adult", "+10 % over the base room". The projection knows the base
price of every night, room and board, so it turns each rule into an amount in the night's tariff.
Base room, base board and base person type are write-model concepts.

Weekday supplements and daily overrides make the tariff of a night differ by weekday or date: the
projection writes a different tariff index for that night (v2 §5: the table only gets longer).

## 7. Restrictions
As v2 (closed, closed channels, CTA, CTD, min/max LOS on arrival, LOS mask, min/max stay through,
min/max advance). The *release* of a contract is v2's min advance. A **minimum-value condition**
(min nights, min rooms, min guests per room, min stay amount) can be attached to a plan for a date
range; min nights is v2's min LOS, rooms and guests are checked once per request, the amount after
the night loop (Decisions, 5).

## 8. Supplements and extras
v2's packages, extended:

- amounts **per age band** (adult, each child band, infant) instead of one per child, and per
  board, per room, per use;
- calculation per room, per person, per stay, on the posting rhythm of v2;
- a package is **mandatory** (v2) or an **optional extra** with a code (e.g. a cot): optional
  extras are added only when the request asks for them, and a plan may refuse extras.

## 9. Offers: conditions and benefits
An offer has **conditions** and a list of **benefits**.

Conditions (all optional, AND-ed), on top of v2's (plans, rooms, boards, channels, booking window,
travel window, min/max nights, min/max advance):
- audience: client or client group, agent types, sale scopes, markets;
- **promo code** (the offer applies only to requests carrying it);
- **loyalty tiers** mask;
- min / max rooms in the request; min / max guests per room;
- guest type (only if the room has children, only adults);
- room use.

Each **benefit** has its own travel window, weekday mask and restrictions (room, use, board, guest
type, loyalty tier), and one effect:
- percent or fixed amount per night / per stay (v2), fixed amounts with their currency;
- free nights (v2);
- **room upgrade**: priced as the requested room, sold as the upgraded room, consuming the
  upgraded room's inventory in the plan's pool; if it is not available the benefit is skipped
  (Decisions, 3); results report both the room sold and the room priced;
- **board upgrade**: priced as the requested board, sold as the upgraded board;
- **points price**: an alternative price in loyalty points (informative, returned with the
  valuation).

Combination stays as v2 (non-combinable alone, combinable in cascade by priority, cheapest wins).
Applying offers is a property of the plan (a plan may refuse offers).

## 10. Commercial model and currency
- net and commissionable plans as v2;
- markup and commission get optional **minimum and maximum amounts** per stay;
- **currency per plan** (v2: per hotel); results are converted to the request currency with the
  rate published in the snapshot, after ranking in the plan's currency converted once per plan;
- **tax included** per plan; when not included, taxes are a separate amount (§11).

## 11. Taxes
As v2 (tourist tax per adult, night, room, with min age and max nights), plus a per-plan VAT rate
for plans priced without taxes.

## 12. Penalties
v2's cancellation tiers become **penalties** with a type: cancellation, **no-show**,
**modification**. The penalty basis adds *percent of loyalty points used*. A penalty may depend on
the payment method; the valuation returns penalties per payment method when they differ.

## 13. Write model only: contracts and derived plans
None of this reaches the engine; the projection flattens it.
- **Contract**: hotel, client, season, period, class, status (edit / production), version, signature
  data, commission and risk terms, observations. Its plans are published together.
- **Derived plans**: a plan defined from another with an operation (`+ − × ÷` and a value) and a
  floor and a ceiling, which may keep its own allotment, release and minimum stay or inherit them,
  and whose sell window starts from the parent's or from its creation.
- **Copies**: copy a plan, copy a period with or without its prices and supplements.
- **Mass changes**: apply an operation to every price of a plan, or of a date range.

## 14. Money and rounding
As v2. Fixed amounts in a currency other than the plan's are converted at publication.

## 15. Hot path, per hotel
1. horizon and hotel stop sales; classify guests and positions; eligible offers and their nights;
2. audience filter of the hotel's plans (client index, masks, sell window in minutes);
3. per (pool, room, use) touched by the surviving plans: inventory over the nights (with fallbacks);
4. per (plan, room): restrictions over the nights; positional weights;
5. per board: one pass over the nights summing `Σ W·slot`; packages and asked extras;
6. offers (conditions, then benefits) only for candidates that can still win; markup with limits;
   currency; keep the cheapest;
7. winner only: round, taxes, penalties, flags.

Still no allocation, no locks, no maps on the hot path: every lookup is an index resolved in §1.

## 16. v2 as a special case

| v2 | v3 |
|---|---|
| one inventory line per room | pool 0 (house), one use *all* per room |
| channel / market masks | audience with client *any* |
| per room, per person, occupancy table | kept; positional is the general case |
| child percent, adult factors | resolved by the projection into positional amounts |
| packages | mandatory packages with one amount per band |
| offer with one effect | offer with one benefit |
| cancellation tiers | penalties of type cancellation |
| currency per hotel | currency of every plan = the hotel's |

## 17. Phases
1. **Audience** (§4) and **sell window in minutes**: request resolution, client dictionary.
2. **Pools and uses** (§3, §5): the largest change to the snapshot.
3. **Positional prices** (§6) and the projection of percentages; per-plan bands.
4. **Offers v3** (§9): conditions and benefits, upgrades, promo codes, loyalty.
5. **Extras, currency, taxes, penalties** (§8, §10–12).
6. **Mixed occupancies** (§1): rooms as a list.

Each phase keeps the golden data of the ports in step and is measured with the v2 benchmarks before
and after: the target is to stay within the v2 per-hotel cost for requests that do not use the new
features, and to report the cost of those that do.

## Decisions
Semantics that real contracts leave open, decided here so the model is unambiguous. Each one can
be revisited without changing the shape of the snapshot.

1. **`max` of a distribution** is the ceiling to which the contract allows `units` to be raised;
   the write model refuses `units > max`. The engine sells `units` only. Overbooking is expressed
   by allotting more units than the house has, not by `max`.
2. **A pool bound to the house** is a hard limit: a plan of that pool is available only if both
   the pool line and the house line have `≥ N` units every night. A booking consumes both.
3. **A room upgrade** is granted on a bookable room: the requested room must be available as
   usual (it is what the client books and pays). The booking consumes the **upgraded** room's
   inventory (the guest sleeps there), in the plan's pool, and the upgraded room must fit the
   occupancy. If it is not available, the benefit does not apply and the offer is evaluated
   without it. An upgrade to the requested room or board itself is no upgrade.
6. **Offers with several benefits** reach the engine as one entry per benefit sharing a group;
   the benefits of a group share the offer's conditions, priority and combinability and apply
   together. On equal price, the outcome with more upgrades wins.
7. **Weekdays** of a benefit select nights (bit 0 = Monday); free nights are counted over the
   selected nights of the window.
8. **Points** are informative: they are returned with the valuation and never compete on price.
9. **Optional extras are a requirement of the request**: an option that cannot provide every extra
   asked for is not an answer (diagnostics: `NO_EXTRA`). Extras are charged times the quantity
   asked. A plan refuses extras by not being in their scope.
10. **Markup limits** are per stay and per plan, and apply to net plans on every channel (also
    where the channel has no markup: the minimum is still charged).
11. **Plan currency**: a plan's prices are converted to the hotel's currency with the plan's
    published rate (parts per million) before markup and ranking; conversion to the request's
    currency is the API's job.
12. **VAT** of plans priced without taxes is returned with the taxes, and the ranking compares what
    the client pays (selling price + VAT).
13. **Penalties** keep v2's tiers; each tier gets a type (cancellation, no-show, modification) and
    the payment methods it applies to. Only cancellation tiers for every method decide the
    *refundable* flag. Penalties on loyalty points are left to the booking service.
14. **Mixed occupancies**: a booking goes in one plan and one board; each room gets its own room
    type. Each room is valued alone (its classification, offers, packages, its inventory line as
    for one unit); the cheapest assignment is chosen by a depth-first search with lower bounds,
    and it is valid when every line (and the house, for pools bound to it) has a unit for each
    room taking it. Markup, its limits and VAT apply once to the booking's net; offer conditions
    on rooms count every room. Rooms with the same occupancy take the v2 path (`N` identical
    rooms).
4. **Child positions** are assigned oldest first (§2), whatever order the request gives the ages
   in. The result is deterministic and independent of how the client lists the children.
5. **Minimum-value conditions** are of four kinds: nights, rooms in the request, guests per room
   and stay amount before offers. The write model rejects any other kind.
