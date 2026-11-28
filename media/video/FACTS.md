# What the video says, and where it comes from

Every number spoken or shown is from `docs/results/JOURNAL.md` (line numbers as of this commit) or the
README; the live scenes show what the public demo answered while it was being filmed (kept in
`build/<lang>/live/<scene>/index.json` → `result`). No other company's system is named or compared:
the only comparison is with the project's own target (200 µs per hotel).

| Scene | Claim (EN) | Source |
|---|---|---|
| pi | "A Raspberry Pi from 2012: one 700 MHz core, 512 MB" | JOURNAL l.19 (machine table: Raspberry Pi 1 Model B rev 2, ARMv6 700 MHz, 1 core, 512 MB); README ("A 2012 Raspberry Pi 1 (one 700 MHz core)"). The board in the photos is the author's (`docs/article/images/raspberry-pi-*.jpg`). |
| pi | "With a complete contract model, it prices a hotel in about 76 µs" | JOURNAL l.641–642, entry "Phase 3 · v2 optimised" (l.594): per hotel evaluated (7 nights, 2A), pi1 **76 µs** at 100 hotels; v2 = the complete model (l.110, `docs/design/model-v2.md`). README: "prices a hotel in about 76 µs". |
| pi | "about 130 searches a second over a 100-hotel destination" | JOURNAL l.632–634: pi1 v2opt, 100 hotels × 3/7/14 nights: 123/s, **131/s**, 131/s (1 / mean, one core). |
| thesis | "most of the cost of a hotel search is contention, not computation … everything a search needs lives in the memory of one process: no network, no database, no locks on the search path" | README, first paragraph (the thesis, word for word in substance). |
| numbers | "0.4 µs on a laptop core" | JOURNAL l.154 / l.649: M3 Max, 100 hotels, 7 nights, 2A, optimised: 40.1 µs per search ÷ 100 hotels = 0.40 µs. Same figure in `docs/article/images/time-per-hotel.png`. |
| numbers | "about 0.8 on a shared cloud vCPU" (chart: 0.81 µs, "about 4 € a month") | JOURNAL l.641: cx23 (shared vCPU) **0.81 µs** per hotel at 100 hotels; price as in the article chart. |
| numbers | "76 on the Pi" | as above (l.642). |
| numbers | "The target was 200" | The spec target (< 200 µs per hotel), chart `time-per-hotel.png` ("target: 200 µs"). |
| arch | "Reads live in memory; writes travel as events" | README "How it works"; `docs/article/images/architecture.png` (redrawn, same boxes and labels). |
| arch | "Each backoffice change writes its event to a Postgres outbox in the same transaction; Kafka carries it to the search nodes, which swap snapshots atomically" | README "How it works" (Events: outbox in the same transaction, relay to Kafka compacted topics; Read side: immutable catalog swapped atomically). |
| arch (on screen) | "Booking API: prebook, book, cancel: tests only", "EventConductor: booking saga" | README "Test bookings"; `docs/api/easytravelapi-v2.md` (Booking). |
| search | "the public demo: a fictional hotel brand, on a live search node" | The site's own banner on every page ("Fictional brand and hotels … bookings are tests"), filmed. |
| search | "Every search evaluates all 1,000 hotels of the destination and lists the cheapest first, a page at a time" | Filmed: "⚡ 1000 hotels evaluated in … µs of compute", "689 of 1000 hotels available · showing 1–20", "Cheapest first", then page 2 ("showing 21–40"). The µs figure on screen is the demo node's own measurement at that moment (shared 1-CPU pod; JOURNAL l.239 and l.765 explain why it is above JMH) and is not narrated. |
| wasm | "the same engine, ported to Rust and compiled to WebAssembly, runs its benchmark right in your browser. No server at all." | JOURNAL l.398 (Rust port, golden-equal, WebAssembly) and the page's own text ("No server and no network"). The benchmark JSON on screen was measured by the recording browser (headless Chromium on the author's laptop): it is that machine's figure, and is not narrated. |
| close | "It's all open source and reproducible" | README (Apache 2.0; "Everything here is reproducible"; every run in the journal). |
| close | "What numbers does yours deliver?" | README; the article's framing (a question to the reader, no comparison). |
| booking *(scripted, not in the current masters)* | "Bookings in the demo are tests: nothing is reserved or charged … held, with a countdown … a test reference … that room is gone" | `docs/api/easytravelapi-v2.md` (15-minute hold, `TEST-` references, no payment data); JOURNAL l.877 (Phase 5: the hold's commit removes the room from the search in ~1.2 ms). The scene films a hotel that `scripts/find-last-unit.mjs` finds by searching only (in the results for 1 room, absent for 2 rooms: a last unit). |
