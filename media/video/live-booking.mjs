// The booking scene: a TEST booking on the public demo, filmed in three parts (see README, "Booking scene"):
//   A (real clock)   the search; the cursor clicks "Book (test)" on a hotel whose offer is a last unit.
//   B (real clock)   the hold page with its countdown, then the confirmation and the TEST- reference.
//   C (real clock)   the same search again: that offer is gone.
// The search page measures its own round trip, so it is filmed on its real clock; the hold page shows a
// countdown, so it is filmed on a paused clock advanced 1/30 s per frame. A click whose page is filmed in the
// next part is a real click whose navigation is cancelled; the next part opens the very URL it led to (the link's
// href), so every request is made exactly once. Nothing is reserved or charged; test bookings are wiped nightly.
import { findLastUnit } from './scripts/find-last-unit.mjs';

const text = (page, sel) => page.locator(sel).first().textContent().then((t) => t ?? '').catch(() => '');
const card = (page, hotel) => page.locator('article.hotel', { has: page.locator('h3', { hasText: hotel }) }).first();

export async function booking(c) {
  const [target] = await findLastUnit(c.site);
  if (!target) throw new Error('no last-unit offer found for the booking scene');
  console.log('booking target', JSON.stringify(target));
  const q = new URLSearchParams({ destination: target.destination, checkin: target.checkin, checkout: target.checkout, adults: '2', children: '0', rooms: '1', channel: '0' });
  const searchUrl = `/search?${q}`;
  const ready = async (p) => /hotels available/.test(await text(p, '#summary'));
  let bookHref = null, backHref = null, before = null;

  // A: the search, then a real click on "Book (test)" (its navigation is filmed in part B)
  await c.shot('booking', c.open(searchUrl, ready), async (s, page) => {
    await page.route((u) => u.pathname === '/book', (r) => r.abort());
    before = await text(page, '#summary');
    const k = card(page, target.hotel);
    const btn = k.locator('a.btn', { hasText: 'Book (test)' });
    bookHref = await btn.getAttribute('href');
    await s.cameraNow('full');
    await s.hold(0.5);
    const box = await k.boundingBox();
    await s.wheel(Math.max(0, box.y - 300), 0.7);           // bring the hotel's card into view
    await s.camera(k, { zmax: 1.5, pad: 40, dur: 0.8 });
    await s.until(s.cue(1) - 1.2);
    await s.click(btn, { dur: 0.8 });
    s.result = { target, before };
  }, { until: 'c1-0.2' });

  // B: the hold (real clock: the countdown ticks in real seconds), the test booking, its TEST- reference
  await c.shot('booking', c.open(bookHref, async (p) => (await p.locator('.held').count()) > 0 && (await p.locator('#countdown').count()) > 0), async (s, page) => {
    await page.route((u) => u.pathname === '/search', (r) => r.abort());
    await s.cameraNow('full');
    await s.camera(['.held', '#countdown'], { zmax: 1.6, pad: 40, dur: 0.6 });
    await s.until(s.cue(2) - 1.6);
    await s.camera('full', { dur: 0.5 });
    await s.click('input[name="name"]', { dur: 0.5 });
    await s.type('Jane Test');
    const sb = await s.box('#submit');                      // the button sits below the fold: scroll it into view on camera
    if (sb.y + sb.height > s.vh - 60) await s.wheel(sb.y + sb.height - s.vh + 160, 0.5);
    await s.click('#submit', { dur: 0.4 });
    await s.waitFor(async () => /confirmed/i.test(await text(page, '#title')), 6);
    await s.camera(['#title', '.reference'], { zmax: 1.7, pad: 40, dur: 0.6 });
    s.result = { title: await text(page, '#title'), reference: await text(page, '.reference strong'), countdown: null };
    const back = page.locator('a.btn.ghost', { hasText: 'Back to the search' });
    backHref = await back.getAttribute('href');
    await s.until(s.cue(3) - 1.0);
    await s.click(back, { dur: 0.6 });
  }, { clock: 'real', from: 'c1-0.2', until: 'c3-0.3' });   // real clock: under a paused clock the hold page never finished loading

  // C: the same search again: the offer that was a last unit is gone
  await c.shot('booking', c.open(backHref ?? searchUrl, ready), async (s, page) => {
    const after = await text(page, '#summary');
    const still = await card(page, target.hotel).count();
    s.cursor = false;
    await s.cameraNow('full');
    await s.camera('#summary', { zmax: 1.8, pad: 50, dur: 0.6 });
    s.result = { before, after, hotelStillListed: still > 0, room: still ? await card(page, target.hotel).locator('.option').first().textContent() : null };
    console.log('booking after', JSON.stringify(s.result));
  }, { from: 'c3-0.3' });
}
