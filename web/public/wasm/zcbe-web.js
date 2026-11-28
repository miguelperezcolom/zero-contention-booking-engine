// Adapter between the site's /try-in-your-browser page (web/README.md) and the Rust engine compiled
// to WebAssembly (ports/rust/wasm). The engine runs entirely in this tab: no server is involved.
import { createEngine } from './zcbe.js';

let engine;

export default async function init() {
  engine = await createEngine(new URL('./zcbe.wasm', import.meta.url));
}

export async function loadCatalog() {
  const loaded = await engine.loadCatalog(new URL('./destination-1.zcbb.gz', import.meta.url));
  return { firstDate: '2027-01-01', loaded };
}

export function search(params) {
  return engine.search({ ...params, destination: Number(params.destination) });
}

export function bench(params) {
  const nights = params.checkin && params.checkout
    ? Math.round((Date.parse(params.checkout) - Date.parse(params.checkin)) / 86400000) : 7;
  return engine.bench(Number(params.iterations) || 2000, { nights, destination: Number(params.destination) });
}
