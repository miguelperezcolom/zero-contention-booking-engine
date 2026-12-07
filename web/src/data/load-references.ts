// Reference machines for the load-test panel. Every figure comes from docs/results/JOURNAL.md (the
// entry is named in `source`); nothing here is estimated. Hotel counts, not destination ids: the id
// of a destination depends on the node's catalog (the default benchmark catalog is
// 10/50/100/500/1000 hotels, so destination 1 = 50 and 2 = 100; with -Dzcbe.hotels=10,100,1000 or the
// golden catalog, 1 = 100 and 2 = 1000).

export interface Reference {
  hotels: number;          // hotels in the destination searched
  machine: string;
  engine: string;          // node and model
  generator: string;       // where the load came from
  sustained: number;       // highest offered rate that passed (served ≥ 95 %, errors ≤ 1 %), req/s
  atLimit?: string;        // what happened at or past it
  lowerBound?: boolean;    // the ladder ended before saturation: the node can do more
  caveat?: string;
  source: string;          // journal entry
  json?: string;           // raw result in web/public, viewable on the panel
}

export const REFERENCES: Reference[] = [
  {
    hotels: 100, machine: 'Raspberry Pi 1 Model B (ARMv6 700 MHz, 1 core)', engine: 'Java search node, model v3, 1 thread',
    generator: 'laptop over Wi-Fi (LAN)', sustained: 40,
    atLimit: '38 served at 40 offered with p99 1,745 ms; clean at 20/s (p50 24.5 ms, p99 55.6 ms); 60 offered → 42 served, 26.6 % 503',
    source: '2026-12-05 · HTTP · the Raspberry Pi 1 serving real requests over the LAN',
    json: '/load-results/2026-12-05-pi1-java-v3-100-hotels.json',
  },
  {
    hotels: 100, machine: 'Hetzner cx23, 2 shared vCPU (Intel Skylake)', engine: 'Java search node, model v3, 2 threads',
    generator: 'same pod (loopback, shares the 2 vCPU)', sustained: 1000,
    atLimit: '2,000 offered → 1,975 served, first 503s (1.2 %)',
    source: '2026-12-05 · Requests per CPU-second · Java and Rust nodes (and the 2026-12-06 article review)',
  },
  {
    hotels: 100, machine: 'Hetzner cx23, 2 shared vCPU (Intel Skylake)', engine: 'Java search node, model v3, 2 threads',
    generator: 'another cx23 node (cluster network)', sustained: 800,
    atLimit: 'p50 10.6 ms, p99 85 ms at 800/s; 1,000 offered collapses. Network-bound, not engine-bound',
    caveat: 'Default benchmark catalog: this was destination 2, labelled “1000 hotels” at first (corrected 2026-12-06).',
    source: '2026-12-05 · HTTP on Hetzner · v2 vs v3 search node (with its 2026-12-06 correction)',
  },
  {
    hotels: 100, machine: 'Hetzner cx23, 2 shared vCPU (AMD EPYC-Rome)', engine: 'Java search node, model v3, 2 threads',
    generator: 'same pod (loopback, shares the 2 vCPU)', sustained: 4000, lowerBound: true,
    atLimit: 'ladder ended at 4,000/s without saturating (p50 0.73 ms, p99 15 ms there)',
    source: '2026-12-05 · HTTP on Hetzner · Rust node vs Java node, same catalog',
    json: '/load-results/2026-12-05-cx23-epyc-java-v3-100-hotels.json',
  },
  {
    hotels: 100, machine: 'Hetzner cx23, 2 shared vCPU (AMD EPYC-Rome)', engine: 'Rust node, model v3, 2 threads',
    generator: 'same pod (loopback)', sustained: 4000, lowerBound: true,
    atLimit: 'ladder ended at 4,000/s without saturating (p99 12.6 ms there)',
    source: '2026-12-05 · HTTP on Hetzner · Rust node vs Java node, same catalog',
  },
  {
    hotels: 100, machine: 'MacBook Pro M3 Max (laptop)', engine: 'Java search node, model v2, 1 worker thread',
    generator: 'vegeta on the same laptop (loopback)', sustained: 8000,
    atLimit: '12,000 offered → 10,732 served (10.5 % 503); p99 2.89 ms at 8,000',
    caveat: 'Older model (v2) and another generator (vegeta); one worker thread, not the whole machine.',
    source: '2026-11-28 · Phase 6 (preliminary) · HTTP end to end',
  },
  {
    hotels: 1000, machine: 'Hetzner cx23, 2 shared vCPU (Intel Skylake)', engine: 'Java search node, model v3, 2 threads',
    generator: 'same pod (loopback)', sustained: 200,
    atLimit: '400 offered → 321 served (17 % 503)',
    source: '2026-12-05 · Requests per CPU-second (and the 2026-12-06 article review)',
  },
  {
    hotels: 1000, machine: 'Hetzner cx23, 2 shared vCPU (AMD EPYC-Rome)', engine: 'Java search node, model v3, 2 threads',
    generator: 'same pod (loopback)', sustained: 600,
    atLimit: 'p50 3.9 ms, p99 17.8 ms at 400/s; 800 offered → 620 served (21.6 % 503)',
    source: '2026-12-05 · HTTP on Hetzner · Rust node vs Java node, same catalog',
    json: '/load-results/2026-12-05-cx23-epyc-java-v3-1000-hotels.json',
  },
  {
    hotels: 1000, machine: 'Hetzner cx23, 2 shared vCPU (AMD EPYC-Rome)', engine: 'Rust node, model v3 + fast paths + inlining',
    generator: 'same pod (loopback)', sustained: 700,
    atLimit: 'two runs; p50 3.8–4.2 ms, p99 21–26 ms at 500/s',
    source: '2026-12-05 · HTTP on Hetzner · Rust node vs Java node, same catalog',
  },
  {
    hotels: 1000, machine: 'MacBook Pro M3 Max (laptop)', engine: 'Java search node, model v2, 1 worker thread',
    generator: 'vegeta on the same laptop (loopback)', sustained: 1000,
    atLimit: '1,500 offered → 1,141 served (23.5 % 503)',
    caveat: 'Older model (v2) and another generator (vegeta); one worker thread, not the whole machine.',
    source: '2026-11-28 · Phase 6 (preliminary) · HTTP end to end',
  },
  {
    hotels: 50, machine: 'Hetzner cx23, 2 shared vCPU (Intel Skylake)', engine: 'Java search node, model v3, 2 threads',
    generator: 'another cx23 node (cluster network)', sustained: 1000,
    atLimit: '1,500 offered collapses; p50 7.3 ms, p99 210 ms at 1,000. Network-bound',
    caveat: 'Default benchmark catalog: this was destination 1, labelled “100 hotels” at first (corrected 2026-12-06).',
    source: '2026-12-05 · HTTP on Hetzner · v2 vs v3 search node (with its 2026-12-06 correction)',
  },
];

/** Hotel counts the references cover, for the panel's selector. */
export const REFERENCE_HOTELS = [...new Set(REFERENCES.map((r) => r.hotels))].sort((a, b) => a - b);
