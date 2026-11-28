// Renders a master frame by frame: the player page (scenes/player.html) exposes render(t); for every frame
// this sets t, waits for any recorded frame of the live site to decode, screenshots 1920x1080 and pipes
// the PNG to ffmpeg. Deterministic: nothing on the page moves on its own.
//
//   node scripts/render-video.mjs <lang>                    # → build/<lang>/video.mp4 (silent)
//   node scripts/render-video.mjs <lang> --stills 3,12.5    # single frames → build/<lang>/stills/
//   node scripts/render-video.mjs <lang> --from 38 --to 55  # a range
//   node scripts/render-video.mjs <lang> --thumb            # the thumbnail still → build/thumb-<lang>.png
import { chromium } from 'playwright';
import { spawn } from 'node:child_process';
import { readFileSync, mkdirSync, existsSync, writeFileSync } from 'node:fs';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const [lang] = process.argv.slice(2);
const arg = (name, dflt) => { const i = process.argv.indexOf(`--${name}`); return i > 0 ? process.argv[i + 1] : dflt; };
const flag = (name) => process.argv.includes(`--${name}`);
const FPS = 30;
const build = resolve(here, `build/${lang}`);
const json = (p) => JSON.parse(readFileSync(p, 'utf8'));

const script = json(`${here}/script.json`);
const strings = json(`${here}/strings.${lang}.json`);
// Real files of the repo, referenced from scenes/player.html (nothing copied, nothing redrawn).
const images = {
  piFront: '../../../docs/article/images/raspberry-pi-front.jpg',
  piBack: '../../../docs/article/images/raspberry-pi-back.jpg',
  mark: '../../../web/public/favicon.svg',
};

function data() {
  if (flag('thumb')) return { lang, strings, images, duration: 1, scenes: [{ id: 'thumb', view: 'thumb', spec: {}, start: 0, dur: 1, cues: [] }], live: {} };
  const tl = json(`${build}/timeline.json`);
  const byId = Object.fromEntries(script.scenes.map((s) => [s.id, s]));
  const scenes = tl.scenes.map((s) => ({ ...s, view: byId[s.id].view, spec: byId[s.id].spec || {} }));
  const live = {};
  for (const s of scenes) if (s.view === 'live') {
    const idx = `${build}/live/${s.id}/index.json`;
    if (!existsSync(idx)) throw new Error(`missing ${idx}: run record-live.mjs ${lang}`);
    const ix = json(idx);
    live[s.id] = { dir: `../build/${lang}/live/${s.id}`, viewport: ix.viewport, origin: ix.origin, frames: ix.frames };
  }
  return { lang, strings, images, duration: tl.duration, scenes, live };
}

const DATA = data();
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1920, height: 1080 }, deviceScaleFactor: 1 });
page.on('pageerror', (e) => { console.error('page error:', e.message); process.exitCode = 1; });
await page.addInitScript((d) => { window.DATA = d; }, DATA);
await page.goto('file://' + resolve(here, 'scenes/player.html'));
await page.addScriptTag({ path: resolve(here, 'scenes/scenes.js') });
await page.addScriptTag({ path: resolve(here, 'scenes/series.js') });
if (process.exitCode) throw new Error('the player failed to boot');
await page.evaluate(() => window.ready);
await page.evaluate(() => window.render(0));
await page.waitForTimeout(500);

async function frameAt(t) {
  await page.evaluate((tt) => window.render(tt), t);
  await page.evaluate(() => window.pending);
  for (let i = 0; ; i++) {
    try { return await page.screenshot({ type: 'png', animations: 'disabled', timeout: 180000 }); }
    catch (e) { if (i >= 2) throw e; console.warn(`  ! screenshot at t=${t.toFixed(2)} retried: ${e.message.split('\n')[0]}`); }
  }
}

if (flag('thumb')) {
  const p = resolve(here, `build/thumb-${lang}.png`);
  mkdirSync(dirname(p), { recursive: true });
  writeFileSync(p, await frameAt(0.5));
  console.log('thumb', p);
  await browser.close(); process.exit(0);
}

const stills = arg('stills', null);
if (stills) {
  mkdirSync(`${build}/stills`, { recursive: true });
  for (const s of stills.split(',').map(Number)) {
    const p = `${build}/stills/t${s.toFixed(2).padStart(7, '0')}.png`;
    writeFileSync(p, await frameAt(s));
    console.log('still', p);
  }
  await browser.close(); process.exit(0);
}

const from = Number(arg('from', 0)), to = Number(arg('to', DATA.duration));
const out = resolve(here, arg('out', `${build}/video.mp4`));
mkdirSync(dirname(out), { recursive: true });
// Near-lossless intermediate (yuv444p, CRF 8); the final encode happens in assemble.sh.
const ff = spawn('ffmpeg', ['-y', '-loglevel', 'error', '-f', 'image2pipe', '-framerate', String(FPS), '-c:v', 'png', '-i', '-',
  '-c:v', 'libx264', '-preset', 'medium', '-crf', '8', '-pix_fmt', 'yuv444p', '-r', String(FPS), out], { stdio: ['pipe', 'inherit', 'inherit'] });
const first = Math.round(from * FPS), last = Math.round(to * FPS);
const started = Date.now();
for (let f = first; f < last; f++) {
  const png = await frameAt(f / FPS);
  if (!ff.stdin.write(png)) await new Promise((r) => ff.stdin.once('drain', r));
  if ((f - first) % (FPS * 10) === 0) console.log(`  t=${(f / FPS).toFixed(0)}s  ${(((f - first) / (last - first)) * 100).toFixed(0)}%  ${((Date.now() - started) / 1000).toFixed(0)}s`);
}
ff.stdin.end();
await new Promise((r) => ff.on('close', r));
await browser.close();
console.log('video', out, `${((Date.now() - started) / 1000).toFixed(0)}s`);
