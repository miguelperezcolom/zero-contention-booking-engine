# Backoffice v3: screens for the v3 model

The v3 model ([model-v3.md](model-v3.md)) adds contracts, pools, positional prices, extras and
offers with benefits. This is the list of screens they need. The bar is the UX of a production
contracting tool: it must take fewer steps and show more consequences than one.

Principles, kept from v2:
- **a task, one screen**: a contract and its tariffs are edited where they are seen, not in a chain
  of pages that reload the same header;
- **draft, validate, publish**: nothing reaches the engine until the whole unit validates against it;
- **show the consequence**: every price edit can be checked against what a search would return.

## Screens

| # | Screen | What it does | Model |
|---|---|---|---|
| 1 | **Contract search** | filters (hotel, client, country, status, season, original version) with results on the same page; open a contract in one click | §13 |
| 2 | **Contract page** | header and terms (commission and markup with limits, risk, observations) in one view; its tariffs with draft status; its pools; **Publish** with a diff of what changes and the engine's validation | §10, §13 |
| 3 | **Tariff editor** (extends v2's) | tabs: general (audience, sell window with time, currency, tax included, offers and extras allowed), seasons, **positional prices** (base + supplements/reductions by position, type, band, board, as amount or percent, with the resolved amount shown), uses, restrictions and release, extras, penalties | §4, §6–8, §10–12 |
| 4 | **Daily view of a tariff** | dates × room, expandable by occupancy and board, showing the **final price** per occupancy; edit in the cell; **mass change** (`+ − × ÷` over a range, preview before applying) | §6, §13 |
| 5 | **Pool calendar** (extends the inventory calendar) | one month per pool: distributions by room and use, units / max / mode / fallback per cell, units sold per tariff, range form | §5 |
| 6 | **Derived tariffs** | create one from another (operation, value, floor, ceiling, own or inherited allotment, release and minimum stay); show the parent and keep the link visible | §13 |
| 7 | **Offers** | conditions and benefits, by contract or by hotel; which tariffs they reach; upgrades and promo codes | §9 |
| 8 | **Price simulator** (new, in 2–4) | rooms, ages, dates, buyer, market, promo code → the engine's answer with the breakdown: nights, supplements, extras, offers applied, markup, taxes, penalties | all |
| 9 | **History** | versions of a tariff and of a contract, with the diff between any two | §13 |

## Order
1. Simulator (8) on the current v2 editor: it is useful at once and becomes the test bench for
   every later screen.
2. Contract search and page (1, 2) with publish and diff.
3. Each model phase brings its screen: audience → tab of 3; pools → 5; positional prices → 3 and 4;
   offers → 7; extras, currency, penalties → tabs of 3; derived tariffs → 6; history → 9.

## Status (2026-12-05)
- **8, price simulator**: done (`/simulator/:id`, from the hotel page): every option with its
  price or the reason it is not sold, night-by-night breakdown, rooms of a mixed booking, penalties.
- **v3 terms** (all of 3–7's model, one screen for now, `/terms/:id`): each term read as a sentence
  (who can buy, offers with conditions and benefits, allotments, derived tariffs, extras, money,
  penalties) and the document that holds them, validated against the engine and published as a new
  contract version (`ContractV3Service`, table `contract_v3`). Dedicated editors per section (3–7)
  replace the document editor one by one; until then the document is the expert's way in.
- Not done: 1–2 (contract search and page with diff), 4 (daily view), 5 (pool calendar), 9 (history).
