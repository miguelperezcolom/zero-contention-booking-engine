// Films the REAL public site (https://zcbe-demo.netlify.app by default, SITE overrides), frame by frame,
// for every live scene of one master.
//
//   node scripts/record-live.mjs <lang>                 # ONLY=search,wasm films some scenes
//
// Reads build/<lang>/timeline.json (scene lengths and sentence cues from the narration) and runs live.mjs:
// what is clicked and filmed, keyed to the narration's sentences (s.untilCue(i)).
//
// Two clocks (a shot chooses one):
//  - 'paused' (the method of the author's other videos): page.clock installed at the real current time and
//    PAUSED; every video frame advances it exactly 1/30 s (clock.runFor) and takes one screenshot. Timers
//    and countdowns run at video speed. Used when the page shows a countdown.
//  - 'real': the page keeps its own clock. Frames are still taken one by one (one screenshot per video
//    frame), but time on the page runs at wall-clock speed while they are taken. Used when the page
//    MEASURES time (the search page's "round trip", the WebAssembly benchmark): a faked clock would make
//    those figures fake. Network replies and measurements are real; only the pacing between frames is not.
// Screenshots are 1440x810 CSS px at deviceScaleFactor 2, so the compositor's camera can zoom without blur.
// The pointer is a cursor overlay injected into the page that follows Playwright's real mouse (moves,
// hovers and clicks are real); the click ring is drawn per frame.
//
// Output per live scene: build/<lang>/live/<scene>/NNNNN.jpg + index.json
//   { fps, viewport, scale, origin, frames: [{ f: "00012.jpg", cam: { cx, cy, z } }] }  (cam in CSS px)
import { chromium } from 'playwright';
import { mkdirSync, writeFileSync, readFileSync, existsSync, rmSync } from 'node:fs';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const [lang] = process.argv.slice(2);
const build = resolve(here, `build/${lang}`);
const FPS = 30, VW = 1440, VH = 810, SCALE = Number(process.env.LIVE_SCALE || 2), QUALITY = Number(process.env.LIVE_QUALITY || 85);
const SITE = (process.env.SITE || 'https://zcbe-demo.netlify.app').replace(/\/$/, '');
const tl = JSON.parse(readFileSync(`${build}/timeline.json`, 'utf8'));
const scenes = Object.fromEntries(tl.scenes.map((s) => [s.id, s]));
const only = process.env.ONLY ? new Set(process.env.ONLY.split(',')) : null;

const eio = (p) => (p < 0.5 ? 4 * p * p * p : 1 - Math.pow(-2 * p + 2, 3) / 2);
const lerp = (a, b, p) => a + (b - a) * p;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** The cursor overlay: UI chrome, not product. Follows the real mouse; the click ring is set per frame. */
const CURSOR = () => {
  const install = () => {
    if (document.getElementById('__rec_cursor')) return;
    const c = document.createElement('div');
    c.id = '__rec_cursor';
    const ringEl = document.createElement('div'); ringEl.id = '__rec_ring'; c.appendChild(ringEl);
    const NS = 'http://www.w3.org/2000/svg', svg = document.createElementNS(NS, 'svg'), path = document.createElementNS(NS, 'path');
    for (const [k, v] of [['width', '30'], ['height', '30'], ['viewBox', '0 0 30 30']]) svg.setAttribute(k, v);
    for (const [k, v] of [['d', 'M3 2 L3 24 L9 18.5 L13.5 28 L17.5 26.2 L13 17 L21 17 Z'], ['fill', '#fff'], ['stroke', '#0b1620'], ['stroke-width', '1.8'], ['stroke-linejoin', 'round']]) path.setAttribute(k, v);
    svg.appendChild(path); c.appendChild(svg);
    Object.assign(c.style, { position: 'fixed', left: '-100px', top: '-100px', width: '30px', height: '30px', zIndex: 2147483647, pointerEvents: 'none', filter: 'drop-shadow(0 3px 5px rgba(0,0,0,.55))' });
    Object.assign(ringEl.style, { position: 'absolute', left: '-22px', top: '-22px', width: '44px', height: '44px', borderRadius: '50%', border: '3px solid #4cb2ff', opacity: 0 });
    document.documentElement.appendChild(c);
  };
  window.__recPos = (x, y) => { install(); const c = document.getElementById('__rec_cursor'); if (c) { c.style.left = x - 3 + 'px'; c.style.top = y - 2 + 'px'; } };
  window.__recRing = (p) => { const r = document.getElementById('__rec_ring'); if (!r) return; r.style.opacity = p <= 0 || p >= 1 ? 0 : String(1 - p); r.style.transform = `scale(${0.4 + p * 1.2})`; };
  window.__recShow = (v) => { const c = document.getElementById('__rec_cursor'); if (c) c.style.display = v ? 'block' : 'none'; };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', install); else install();
};

/** A scene time: seconds, or 'cN' / 'eN' (sentence N starts / ends) with an optional +/- offset. */
const sceneTime = (scene, spec) => {
  if (spec == null) return null;
  if (typeof spec === 'number') return spec;
  const m = String(spec).match(/^(c|e)(-?\d+)([+-][\d.]+)?$/);
  if (!m) throw new Error(`bad scene time ${spec}`);
  let i = +m[2]; if (i < 0) i += scene.cues.length;
  const cue = scene.cues[Math.max(0, Math.min(i, scene.cues.length - 1))];
  return (m[1] === 'c' ? cue.start : cue.end) + (m[3] ? parseFloat(m[3]) : 0);
};

class Shot {
  /** Films [from, end) of the scene (seconds); a scene may be filmed in parts (e.g. two clocks). */
  constructor(page, scene, dir, { vw, vh, from = 0, end = scene.dur, paused }) {
    Object.assign(this, { page, scene, dir, vw, vh, end, paused });
    this.frames = []; this.f = Math.round(from * FPS);
    this.mouse = { x: vw * 0.62, y: vh * 0.72 };
    this.cam = { cx: vw / 2, cy: vh / 2, z: 1 };
    this.camAnim = null; this.ring = null; this.cursor = true;
  }
  get t() { return this.f / FPS; }
  cue(i) { const c = this.scene.cues[i < 0 ? this.scene.cues.length + i : i]; return c ? c.start : this.end; }

  /** One video frame: (paused clock: advance it 1/30 s), update overlays, screenshot. */
  async frame() {
    const p = this.page;
    if (this.paused) await p.clock.runFor(1000 / FPS);
    if (this.camAnim) {
      const a = this.camAnim, q = eio(Math.min(1, (this.f - a.f0) / a.n));
      this.cam = { cx: lerp(a.from.cx, a.to.cx, q), cy: lerp(a.from.cy, a.to.cy, q), z: lerp(a.from.z, a.to.z, q) };
      if (q >= 1) this.camAnim = null;
    }
    const ringP = this.ring != null ? (this.f - this.ring) / 12 : 1;
    await p.evaluate(([rp, show, x, y]) => { window.__recPos?.(x, y); window.__recRing?.(rp); window.__recShow?.(show); }, [ringP, this.cursor, this.mouse.x, this.mouse.y]).catch(() => {});
    if (ringP >= 1) this.ring = null;
    const name = String(this.f).padStart(5, '0') + '.jpg';
    for (let i = 0; ; i++) {
      try { await p.screenshot({ path: `${this.dir}/${name}`, type: 'jpeg', quality: QUALITY, animations: 'allow', caret: 'initial', timeout: 60000 }); break; }
      catch (e) { if (i >= 3) throw e; await sleep(150); }   // a navigation in flight: try again
    }
    this.frames.push({ f: name, cam: { ...this.cam } });
    this.f++;
  }
  /** Hold until scene time t (seconds), filming. */
  async until(t) { while (this.t < Math.min(t, this.end) - 1e-6) await this.frame(); }
  async hold(s) { await this.until(this.t + s); }
  async untilCue(i, offset = 0) { await this.until(this.cue(i) + offset); }
  /** Keep filming until `fn()` is true (a real reply arriving), at most `max` seconds of video. */
  async waitFor(fn, max = 8) {
    const t0 = this.t;
    while (!(await fn().catch(() => false))) { if (this.t - t0 > max) throw new Error(`${this.scene.id}: still waiting at ${this.t.toFixed(1)}s`); await sleep(this.paused ? 40 : 0); await this.frame(); }
  }
  async box(target) {
    if (target && typeof target.x === 'number' && typeof target.width === 'number') return target;   // a box already
    const loc = typeof target === 'string' ? this.page.locator(target).first() : target;
    await loc.waitFor({ state: 'visible', timeout: 60000 });
    const b = await loc.boundingBox();
    if (!b) throw new Error(`no box for ${target}`);
    return b;
  }
  /** Move the real mouse along an eased path to the target's centre, over `dur` seconds. */
  async moveTo(target, dur = 0.8, dx = 0, dy = 0) {
    const b = typeof target.x === 'number' ? { width: 0, height: 0, ...target } : await this.box(target);
    const to = { x: b.x + b.width / 2 + dx, y: b.y + b.height / 2 + dy }, from = { ...this.mouse };
    const n = Math.max(1, Math.round(dur * FPS));
    for (let i = 1; i <= n; i++) {
      const q = eio(i / n);
      this.mouse = { x: lerp(from.x, to.x, q), y: lerp(from.y, to.y, q) - Math.sin(q * Math.PI) * 30 };
      await this.page.mouse.move(this.mouse.x, this.mouse.y);
      await this.frame();
    }
    this.mouse = to;
    await this.page.mouse.move(to.x, to.y);
  }
  async park(dur = 0.5) { await this.moveTo({ x: this.vw - 60, y: this.vh - 40 }, dur); }
  /** A real click at the target (the ring is drawn on the next frames). */
  async click(target, { dur = 0.8 } = {}) {
    if (target) await this.moveTo(target, dur);
    this.ring = this.f;
    await this.page.mouse.click(this.mouse.x, this.mouse.y);
    await this.frame(); await this.frame();
  }
  /** Type into the focused field, one character every other frame. */
  async type(text) { for (const ch of text) { await this.page.keyboard.type(ch); await this.frame(); await this.frame(); } }
  /** Scroll the page with the real wheel, over `dur` seconds. */
  async wheel(dy, dur = 0.8) { const n = Math.max(1, Math.round(dur * FPS)); for (let i = 0; i < n; i++) { await this.page.mouse.wheel(0, dy / n); await this.frame(); } }
  /** Camera: frame a box / locator(s) or 'full', over `dur` seconds (the compositor applies it). */
  async camera(target, { z = null, dur = 1.2, pad = 60, zmax = 2.0 } = {}) {
    let to;
    if (target === 'full') to = { cx: this.vw / 2, cy: this.vh / 2, z: 1 };
    else {
      const bs = await Promise.all([].concat(target).map((t) => this.box(t)));
      const x = Math.min(...bs.map((b) => b.x)), y = Math.min(...bs.map((b) => b.y));
      const b = { x, y, width: Math.max(...bs.map((q) => q.x + q.width)) - x, height: Math.max(...bs.map((q) => q.y + q.height)) - y };
      to = { cx: b.x + b.width / 2, cy: b.y + b.height / 2, z: z ?? Math.max(1, Math.min(zmax, this.vw / (b.width + 2 * pad), this.vh / (b.height + 2 * pad))) };
      const hw = this.vw / 2 / to.z, hh = this.vh / 2 / to.z;   // keep the view inside the page
      to.cx = Math.min(this.vw - hw, Math.max(hw, to.cx)); to.cy = Math.min(this.vh - hh, Math.max(hh, to.cy));
    }
    this.camAnim = { f0: this.f, n: Math.max(1, Math.round(dur * FPS)), from: { ...this.cam }, to };
  }
  async cameraNow(target, opts = {}) { await this.camera(target, { ...opts, dur: 0.001 }); this.cam = this.camAnim.to; this.camAnim = null; }
}

const browser = await chromium.launch();
const ctx = {
  site: SITE, lang, scenes, sleep,
  /**
   * Film live scene `sceneId` (or a part of it: [from, until), scene times). `open(page)` runs off camera
   * (navigate, wait until ready), then `script(s, page)` films. opts.clock: 'real' (default) or 'paused'.
   */
  async shot(sceneId, open, script, { clock = 'real', from = null, until = null, viewport = { w: VW, h: VH } } = {}) {
    const scene = scenes[sceneId];
    if (!scene) { console.log(`shot ${sceneId}: not in this timeline, skipped`); return; }
    if (only && !only.has(sceneId)) return;
    const onFrame = (t) => Math.round(t * FPS) / FPS;
    const t0s = onFrame(sceneTime(scene, from) ?? 0), t1s = until == null ? scene.dur : onFrame(sceneTime(scene, until));
    const dir = `${build}/live/${sceneId}`;
    if (t0s === 0) rmSync(dir, { recursive: true, force: true });
    mkdirSync(dir, { recursive: true });
    const context = await browser.newContext({ viewport: { width: viewport.w, height: viewport.h }, deviceScaleFactor: SCALE, colorScheme: 'light', locale: 'en-GB', timezoneId: 'UTC' });
    const page = await context.newPage();
    await page.addInitScript(CURSOR);
    const paused = clock === 'paused';
    if (paused) await page.clock.install({ time: new Date() });   // the real time: the server's hold expiry is real
    await open(page);
    if (paused) {
      await page.clock.pauseAt(new Date(Date.now() + 1000));
      for (let i = 0; i < 20; i++) { await page.clock.runFor(100); await sleep(30); }
    }
    await page.waitForLoadState('networkidle').catch(() => {});
    const s = new Shot(page, scene, dir, { vw: viewport.w, vh: viewport.h, from: t0s, end: t1s, paused });
    await page.mouse.move(s.mouse.x, s.mouse.y);
    const started = Date.now();
    try { await script(s, page); }
    catch (e) {
      await page.screenshot({ path: `${build}/live/${sceneId}-error.png` }).catch(() => {});
      console.error(`  ! ${sceneId}: failed at ${s.t.toFixed(1)}s on ${page.url()} — screenshot ${build}/live/${sceneId}-error.png`);
      throw e;
    }
    await s.until(t1s);
    const want = Math.round((t1s - t0s) * FPS);
    if (s.frames.length > want) { console.warn(`  ! ${sceneId}: the part ran ${((s.frames.length - want) / FPS).toFixed(2)}s over its narration; trimmed`); s.frames.length = want; }
    const before = t0s > 0 && existsSync(`${dir}/index.json`) ? JSON.parse(readFileSync(`${dir}/index.json`, 'utf8')).frames : [];
    if (t0s > 0 && before.length !== Math.round(t0s * FPS)) throw new Error(`${sceneId}: part from ${t0s}s starts at frame ${Math.round(t0s * FPS)}, the parts before it end at ${before.length}`);
    writeFileSync(`${dir}/index.json`, JSON.stringify({ fps: FPS, viewport, scale: SCALE, origin: new URL(SITE).host, recordedAt: new Date().toISOString(), result: s.result ?? null, frames: [...before, ...s.frames] }));
    console.log(`shot ${sceneId} [${t0s.toFixed(1)}–${t1s.toFixed(1)}s, ${clock} clock]: ${s.frames.length} frames in ${((Date.now() - started) / 1000).toFixed(0)}s`);
    await context.close();
    return s.result;
  },
  /** Open a page of the site and wait until `ready` (a selector or a function of the page) holds — off camera. */
  open: (path, ready) => async (page) => {
    await page.goto(/^https?:/.test(path) ? path : SITE + path);
    for (let i = 0; i < 300; i++) {
      const ok = typeof ready === 'function' ? await ready(page).catch(() => false) : await page.locator(ready).first().isVisible().catch(() => false);
      if (ok) break;
      await sleep(100);
    }
  },
};

const mod = await import(resolve(here, 'live.mjs'));
try { await mod.run(ctx); } finally { await browser.close(); }
console.log(`live ${lang}: done`);
