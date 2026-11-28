// The Rust search engine in the browser (or Node >= 18): ES module around zcbe.wasm.
//
//   import { createEngine } from './zcbe.js';
//   const engine = await createEngine();                       // fetches ./zcbe.wasm next to this file
//   await engine.loadCatalog('./destination-1.zcbb.gz');       // URL, Response or bytes; gzip detected
//   const page = engine.search({ destination: 1, checkin: '2027-03-01', checkout: '2027-03-08', occupancy: '2-5-9' });
//   const b = engine.bench(2000);                              // { usPerSearch, nsPerHotel, ... }
//
// search() answers like GET /v2/hotel/available of the search node (same parameters, same JSON).

const encoder = new TextEncoder();
const decoder = new TextDecoder();

async function bytesOf(source) {
  if (source instanceof Uint8Array) return source;
  if (source instanceof ArrayBuffer) return new Uint8Array(source);
  if (ArrayBuffer.isView(source)) return new Uint8Array(source.buffer, source.byteOffset, source.byteLength);
  const response = source instanceof Response ? source : await fetch(source);
  if (!response.ok) throw new Error(`fetch ${response.url}: HTTP ${response.status}`);
  return new Uint8Array(await response.arrayBuffer());
}

async function gunzipIfNeeded(bytes) {
  if (bytes.length < 2 || bytes[0] !== 0x1f || bytes[1] !== 0x8b) return bytes;
  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
  return new Uint8Array(await new Response(stream).arrayBuffer());
}

function epochDay(date = new Date()) {
  return Math.floor(Date.UTC(date.getFullYear(), date.getMonth(), date.getDate()) / 86400000);
}

function queryString(params) {
  if (typeof params === 'string') return params.startsWith('?') ? params.slice(1) : params;
  return Object.entries(params)
    .filter(([, v]) => v !== undefined && v !== null && v !== '')
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(Array.isArray(v) ? v.join('-') : String(v))}`)
    .join('&');
}

/** @param wasm URL/string/Response/bytes of zcbe.wasm, or a compiled WebAssembly.Module */
export async function createEngine(wasm) {
  let instance;
  if (wasm instanceof WebAssembly.Module) {
    instance = await WebAssembly.instantiate(wasm, {});
  } else {
    const bytes = await bytesOf(wasm ?? new URL('./zcbe.wasm', import.meta.url));
    ({ instance } = await WebAssembly.instantiate(bytes, {}));
  }
  return new Engine(instance.exports);
}

export class Engine {
  constructor(exports) {
    this.x = exports;
    this.destination = -1;
    this.hotels = 0;
  }

  write(bytes) {
    const ptr = this.x.input(bytes.length);                     // may grow memory: view after the call
    new Uint8Array(this.x.memory.buffer, ptr, bytes.length).set(bytes);
  }

  read(len) {
    return decoder.decode(new Uint8Array(this.x.memory.buffer, this.x.output(), len));
  }

  /** Loads a ZCBB bundle (URL, Response or bytes; gzip or not). Returns { hotels, destination, ms }. */
  async loadCatalog(source) {
    const bytes = await gunzipIfNeeded(await bytesOf(source));
    const t0 = performance.now();
    this.write(bytes);
    const n = this.x.load_bundle();
    if (n < 0) throw new Error('not a ZCBB bundle');
    this.hotels = n;
    this.destination = this.x.first_destination();
    return { hotels: n, destination: this.destination, ms: performance.now() - t0 };
  }

  /**
   * Same parameters as /v2/hotel/available: destination, checkin, checkout (yyyy-mm-dd),
   * occupancy ("2-5-9" = 2 adults, children of 5 and 9), rooms, channel, market, bookingDate
   * (default today), limit (default 50), offset. Object or query string. Returns the JSON page,
   * or { error, status } for a bad request.
   */
  search(params) {
    this.write(encoder.encode(queryString(params)));
    const t0 = performance.now();
    const found = this.x.search(epochDay());
    const nanos = (performance.now() - t0) * 1e6;
    const page = JSON.parse(this.read(this.x.render(nanos)));
    if (found < 0) page.status = -found;
    return page;
  }

  /** The last search's options in the format of golden expected.csv (for tests). */
  searchCsv(params) {
    this.write(encoder.encode(queryString(params)));
    const found = this.x.search(epochDay());
    if (found < 0) throw new Error(this.read(this.x.render(0)));
    return this.read(this.x.render_csv());
  }

  /**
   * Times `n` searches over the whole destination in this JavaScript engine, cycling over the
   * benchmark request mix (7 nights, 2 adults, varied dates/channels/lead times), after a warm-up.
   */
  bench(n = 2000, { nights = 7, destination = this.destination, warmup = Math.min(n, 500) } = {}) {
    if (this.hotels === 0) throw new Error('load a catalog first');
    this.x.run_searches(destination, nights, warmup);
    const t0 = performance.now();
    const checksum = this.x.run_searches(destination, nights, n);
    const ms = performance.now() - t0;
    const hotels = this.x.hotels_in(destination);
    return {
      searches: n, hotels, nights, totalMs: ms,
      usPerSearch: (ms * 1000) / n,
      nsPerHotel: (ms * 1e6) / n / hotels,
      searchesPerSecond: n / (ms / 1000),
      checksum,
    };
  }
}
