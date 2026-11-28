// The compositor runtime (adapted from the author's EventConductor video series). window.render(t) draws
// the master at t seconds — nothing moves on its own, so rendering frame by frame
// (scripts/render-video.mjs) is deterministic.
// window.DATA (built by render-video.mjs):
//   { lang, strings, duration, images: { name: url },
//     scenes: [{ id, view, spec, start, dur, cues: [{start, end, text}] }],
//     live: { <scene>: { dir, viewport, origin, frames: [{ f, cam }] } } }   // real site frames
// Scene views register in window.VIEWS (scenes/scenes.js) before this file's boot runs.
(() => {
  const D = window.DATA;
  const $ = (sel, root = document) => root.querySelector(sel);
  const clamp = (v, a = 0, b = 1) => Math.max(a, Math.min(b, v));
  const seg = (t, a, b) => clamp((t - a) / (b - a));
  const lerp = (a, b, p) => a + (b - a) * p;
  const eio = (p) => (p < 0.5 ? 4 * p * p * p : 1 - Math.pow(-2 * p + 2, 3) / 2);
  const eout = (p) => 1 - Math.pow(1 - p, 3);
  const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  const el = (tag, cls, html, parent) => { const e = document.createElement(tag); if (cls) e.className = cls; if (html != null) e.innerHTML = html; if (parent) parent.appendChild(e); return e; };
  const css = (e, o) => { for (const k in o) e.style[k] = typeof o[k] === 'number' && !['opacity', 'zIndex', 'fontWeight', 'lineHeight'].includes(k) ? o[k] + 'px' : o[k]; return e; };
  /** On-screen text of the master's language. Inline **x** → amber, `x` → azure mono. */
  const S = (key) => { const v = D.strings[key]; if (v == null) throw new Error(`missing string ${key} (${D.lang})`); return v; };
  const rich = (s) => esc(s).replace(/\*\*(.+?)\*\*/g, '<b class="amber">$1</b>').replace(/`(.+?)`/g, '<span class="accent" style="font-family:var(--mono)">$1</span>');
  /** A time inside a scene: seconds, 'c2' (cue 2 starts), 'e2' (cue 2 ends), 'end', with +/- offsets. */
  const at = (sc, spec) => {
    if (typeof spec === 'number') return spec;
    const m = String(spec).match(/^(c|e|end)(-?\d+)?([+-][\d.]+)?$/);
    if (!m) throw new Error(`bad time ${spec}`);
    const off = m[3] ? parseFloat(m[3]) : 0;
    if (m[1] === 'end') return sc.dur + off;
    let i = parseInt(m[2], 10); if (i < 0) i += sc.cues.length;
    const cue = sc.cues[clamp(i, 0, sc.cues.length - 1)];
    if (!cue) return off;
    return (m[1] === 'c' ? cue.start : cue.end) + off;
  };
  /** 0→1 as something appears over [a, a+fi] and back to 0 over [b-fo, b]. */
  const vis = (t, a, b = 1e9, fi = 0.4, fo = 0.4) => Math.min(seg(t, a, a + fi), 1 - seg(t, b - fo, b));
  /** Fade + rise an element in at time a. */
  const rise = (e, t, a, dy = 22, fi = 0.5) => { const v = vis(t, a, 1e9, fi); e.style.opacity = v; e.style.transform = `translateY(${(1 - eout(v)) * dy}px)`; return v; };
  const pending = [];

  function windowEl(root, { x, y, w, h, title, cls = '' }) {
    const win = el('div', 'win ' + cls, null, root);
    css(win, { left: x, top: y, width: w, height: h });
    const bar = el('div', 'bar', '<i style="background:#ff5f57"></i><i style="background:#febc2e"></i><i style="background:#28c840"></i>', win);
    el('span', 'fn', title, bar);
    const body = el('div', 'body', null, win);
    return { win, body, bh: h - 52, bw: w };
  }

  /** Labels over a scene (captions, notices). spec.pills: [{key, from, to, x, y, right, bottom, cls}] */
  function pillEls(root, sc) {
    const ps = (sc.spec.pills || []).map((p) => { const e = el('div', 'pill ' + (p.cls || ''), rich(S(p.key)), root); css(e, { left: p.x ?? 'auto', right: p.right ?? 'auto', top: p.y ?? 'auto', bottom: p.bottom ?? 'auto' }); return { e, a: at(sc, p.from ?? 0.4), b: at(sc, p.to ?? 'end') }; });
    return (t) => { for (const p of ps) { const v = vis(t, p.a, p.b); p.e.style.opacity = v; p.e.style.transform = `translateY(${(1 - eout(v)) * 12}px)`; } };
  }

  const VIEWS = (window.VIEWS = Object.assign({
    /** The real public site, filmed frame by frame by record-live.mjs; the camera was keyed by the recorder. */
    live(root, sc) {
      const L = D.live[sc.id];
      if (!L) throw new Error(`no live frames for ${sc.id} — run record-live first`);
      const g = { x: 88, y: 22, w: 1744, h: 1036 };
      const { body, bw, bh } = windowEl(root, { ...g, title: `<b>${esc(L.origin)}</b>  ·  ${esc(S(sc.spec.app ?? 'live.app'))}`, cls: 'console' });
      const img = el('img', 'frame', null, body);
      const VPW = L.viewport.w, VPH = L.viewport.h;
      css(img, { width: VPW, height: VPH });
      const base = bw / VPW;
      const pills = pillEls(root, sc);
      let last = null;
      return (t) => {
        const i = clamp(Math.floor(t * 30 + 1e-6), 0, L.frames.length - 1);
        const fr = L.frames[i];
        const src = `${L.dir}/${fr.f}`;
        if (src !== last) { img.src = src; last = src; pending.push(img.decode().catch(() => {})); }
        const k = base * fr.cam.z;
        const cx = clamp(fr.cam.cx * k, bw / 2, VPW * k - bw / 2), cy = clamp(fr.cam.cy * k, bh / 2, Math.max(bh / 2, VPH * k - bh / 2));
        img.style.transform = `translate(${bw / 2 - cx}px, ${bh / 2 - cy}px) scale(${k})`;
        pills(t);
      };
    },
  }, window.VIEWS || {}));

  /* ---------- boot ---------- */
  const stage = $('#stage');
  const H = { $, el, css, clamp, seg, lerp, eio, eout, esc, vis, rise, at, S, rich, windowEl, pillEls, D };
  window.H = H;
  const built = D.scenes.map((sc) => {
    const root = el('section', 'scene', null, stage);
    root.dataset.id = sc.id;
    const view = VIEWS[sc.view];
    if (!view) throw new Error(`no view ${sc.view} for scene ${sc.id}`);
    const draw = view(root, sc, H);
    const pills = sc.view === 'live' || !(sc.spec?.pills?.length) ? null : pillEls(root, sc);
    return { sc, root, draw: pills ? (t) => { draw(t); pills(t); } : draw };
  });
  const FADE = 0.4;
  window.DURATION = D.duration;
  window.render = (T) => {
    pending.length = 0;
    for (const b of built) {
      const { sc } = b, t = T - sc.start;
      const first = sc === D.scenes[0], lastSc = sc === D.scenes[D.scenes.length - 1];
      const o = Math.min(first ? (t >= 0 ? 1 : 0) : seg(t, -FADE / 2, FADE / 2), lastSc ? (t <= sc.dur ? 1 : 0) : 1 - seg(t, sc.dur - FADE / 2, sc.dur + FADE / 2));
      b.root.style.opacity = o;
      b.root.style.visibility = o > 0 ? 'visible' : 'hidden';
      if (o > 0) b.draw(clamp(t, 0, sc.dur));
    }
    window.pending = Promise.all(pending);
  };
  window.ready = Promise.all([document.fonts.ready, ...[...document.images].map((i) => i.decode().catch(() => {}))]);
})();
