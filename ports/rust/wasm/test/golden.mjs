// Golden test of the WebAssembly build (Node >= 18): loads wasm/pkg (zcbe.wasm + the gzipped
// bundle of destination 1), answers every request of that destination in ports/golden/requests.csv
// through the query-string API, and diffs against expected.csv.
//   node wasm/test/golden.mjs            (after wasm/build.sh)
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { createEngine } from '../pkg/zcbe.js';

const here = dirname(fileURLToPath(import.meta.url));
const pkg = join(here, '..', 'pkg');
const golden = process.env.ZCBE_GOLDEN ?? join(here, '..', '..', '..', 'golden');

const engine = await createEngine(readFileSync(join(pkg, 'zcbe.wasm')));
const loaded = await engine.loadCatalog(readFileSync(join(pkg, 'destination-1.zcbb.gz')));
console.log(`catalog: ${loaded.hotels} hotels of destination ${loaded.destination}, decoded in ${loaded.ms.toFixed(0)} ms`);

const iso = (day) => new Date(day * 86400000).toISOString().slice(0, 10);
const expected = new Map();
for (const line of readFileSync(join(golden, 'expected.csv'), 'utf8').trim().split('\n').slice(1)) {
  const id = line.slice(0, line.indexOf(','));
  expected.set(id, (expected.get(id) ?? '') + line + '\n');
}

let total = 0;
let equal = 0;
const diffs = [];
for (const line of readFileSync(join(golden, 'requests.csv'), 'utf8').trim().split('\n').slice(1)) {
  const [id, destination, checkIn, nights, bookingDay, adults, ages, rooms, channel, market, bookingMinute, client,
    clientGroup, agentType, saleScope, promo, loyalty, extras, extraRooms] = line.split(',');
  if (Number(destination) !== loaded.destination) continue;
  total++;
  const occupancy = [adults, ...ages.split(';').filter((a) => a !== '')].join('-');
  const params = {
    destination, checkin: iso(+checkIn), checkout: iso(+checkIn + +nights), occupancy,
    channel, market, bookingDate: iso(+bookingDay), bookingMinute, client, clientGroup, agentType, saleScope,
    promo, loyalty, extras,
  };
  if (extraRooms) params.extraRooms = extraRooms; else params.rooms = rooms;
  const csv = engine.searchCsv(params);
  const actual = csv.replace(/^0,/gm, `${id},`);
  if (actual === (expected.get(id) ?? '')) equal++;
  else if (diffs.length < 5) diffs.push(`request ${id}:\n got  ${actual.split('\n')[0]}\n want ${(expected.get(id) ?? '').split('\n')[0]}`);
}

const page = engine.search({ destination: loaded.destination, checkin: '2027-03-01', checkout: '2027-03-08', occupancy: '2', limit: 3 });
console.log(`sample page: ${page.meta.hotelsAvailable} available, cheapest ${page.hotels[0]?.bestDeal.total.amount} EUR`);
const b = engine.bench(2000);
console.log(`bench (node ${process.version}): ${b.usPerSearch.toFixed(1)} µs per search, ${b.nsPerHotel.toFixed(0)} ns per hotel`);

console.log(`wasm golden: ${equal}/${total} requests equal`);
if (diffs.length || total === 0) {
  console.error(diffs.join('\n'));
  process.exit(1);
}
