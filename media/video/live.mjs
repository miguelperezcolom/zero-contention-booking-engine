// What is really done and filmed on the public demo (https://zcbe-demo.netlify.app), in order.
// Every click is a real click on the real site; every figure on screen is what the site answered.
// Hotels, prices and availability are the demo's synthetic data; bookings are TEST bookings.

const text = (page, sel) => page.locator(sel).first().textContent().then((t) => t ?? '');

export async function run(c) {
  // search: the home page → the 1,000-hotel destination → results, cheapest first → the next page.
  await c.shot('search', c.open('/', async (p) => (await p.locator('#f-destination option[value="4"]').count()) > 0), async (s, page) => {
    await s.cameraNow('full');
    await s.hold(0.4);
    await s.click('#f-destination', { dur: 0.7 });
    await page.selectOption('#f-destination', '4');          // Villa Mercado · 1000 hotels (a native select)
    await s.hold(0.4);
    await s.click(page.locator('form#search-form button[type="submit"]'), { dur: 0.7 });
    await s.waitFor(async () => /hotels available/.test(await text(page, '#summary')) && await page.locator('#speed').isVisible());
    s.result = { summary: await text(page, '#summary'), speed: await text(page, '#speed') };
    await s.park(0.4);
    await s.untilCue(1, 0);
    await s.camera(['#speed', '#summary'], { zmax: 1.7, dur: 1.0 });
    await s.untilCue(1, 2.8);
    await s.camera('full', { dur: 0.6 });
    await s.hold(0.4);
    await s.wheel(5200, 1.6);                                  // down the first page: twenty hotels, cheapest first
    await s.click(page.locator('#pager a', { hasText: 'Next' }), { dur: 0.6 });
    await s.waitFor(async () => /showing 21/.test(await text(page, '#summary')));
    s.result.page2 = await text(page, '#summary');
    await s.park(0.4);
  });

  // wasm: the Rust port compiled to WebAssembly, benchmarked in this browser tab (no server involved).
  await c.shot('wasm', c.open('/try-in-your-browser/', async (p) => /Engine loaded/.test(await text(p, '#w-status'))), async (s, page) => {
    await s.cameraNow('full');
    await s.hold(0.5);
    await s.click('#w-bench', { dur: 0.8 });
    await s.waitFor(async () => /Benchmark finished/.test(await text(page, '#w-status')), 20);
    s.result = { bench: await text(page, '#w-out') };
    await s.park(0.4);
    const st = await s.box('#w-status'), out = await s.box('#w-out');   // the status line and the JSON (left part of its panel)
    await s.camera({ x: st.x, y: st.y, width: 640, height: out.y + out.height - st.y }, { zmax: 1.8, pad: 40, dur: 1.0 });
  });

  if (c.scenes.booking) {
    const { booking } = await import('./live-booking.mjs');
    await booking(c);
  }
}
