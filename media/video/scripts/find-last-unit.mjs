// Read-only probe for the booking scene: a hotel whose best offer is a last unit, i.e. the hotel is in the
// results when searching 1 room and absent when searching 2 rooms (same dates, occupancy, channel), and the
// offer is allotment-managed (not on request). Booking that unit takes the offer out of the search, which is
// what the scene shows. Nothing is held or booked here: only searches.
//
//   node scripts/find-last-unit.mjs [site]   → prints the candidates, best (top-ranked, fewest results) first
const iso = (d) => d.toISOString().slice(0, 10);

export async function findLastUnit(site, { destinations = ['1', '0'], tries = 100, maxRank = 3, want = 3 } = {}) {
  const avail = async (q) => {
    const r = await fetch(`${site}/api/v2/hotel/available?${new URLSearchParams({ occupancy: '2', channel: '0', limit: '50', offset: '0', ...q })}`);
    if (!r.ok) throw new Error(`available: ${r.status}`);
    return r.json();
  };
  const found = [];
  for (const destination of destinations) {
    for (let k = 0; k < tries && found.length < want; k++) {
      const nights = 3;
      const d0 = new Date(Date.UTC(2027, 7, 1) + k * 86400000);
      const q = { destination, checkin: iso(d0), checkout: iso(new Date(d0.getTime() + nights * 86400000)) };
      const one = await avail({ ...q, rooms: '1' });
      const two = await avail({ ...q, rooms: '2' });
      const inTwo = new Set(two.hotels.map((h) => h.hotelId));
      one.hotels.forEach((h, rank) => {
        if (rank <= maxRank && !inTwo.has(h.hotelId) && !h.bestDeal.onRequest)
          found.push({ ...q, rank, available: one.meta.hotelsAvailable, hotelId: h.hotelId, hotel: h.hotelName, room: h.bestDeal.roomName, rateId: h.bestDeal.rateId, total: h.bestDeal.total.amount });
      });
    }
  }
  return found.sort((a, b) => a.rank - b.rank || a.available - b.available);
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const site = (process.argv[2] || process.env.SITE || 'https://zcbe-demo.netlify.app').replace(/\/$/, '');
  console.log(JSON.stringify(await findLastUnit(site), null, 1));
}
