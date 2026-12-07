// Hand-written SVG line charts for the load-test panel: no chart library, no CDN.
// One y-axis per chart (throughput, latency and errors are separate charts), thin 2px lines, a
// legend plus direct end labels, and a crosshair tooltip on hover.

export interface Series {
  name: string;
  color: string;
  dashed?: boolean;
  values: (number | null)[];
}

export interface ChartSpec {
  xs: number[];                       // x values (seconds since the ladder started)
  xMin?: number;                      // x range, if not the data's
  xMax?: number;
  series: Series[];
  yLog?: boolean;                     // log10 y scale (latency)
  yMax?: number;                      // fixed top (errors: 100)
  fmtY: (v: number) => string;        // tick labels and tooltip values
  fmtX: (v: number) => string;
  height?: number;
  ariaLabel: string;
  bands?: { from: number; to: number; label: string }[]; // ladder steps, shaded alternately
}

const NS = 'http://www.w3.org/2000/svg';

function svgEl<K extends keyof SVGElementTagNameMap>(tag: K, attrs: Record<string, string | number>, text?: string) {
  const e = document.createElementNS(NS, tag);
  for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v));
  if (text !== undefined) e.textContent = text;
  return e;
}

function niceStep(range: number, ticks: number): number {
  const raw = range / Math.max(1, ticks);
  const mag = 10 ** Math.floor(Math.log10(raw));
  const n = raw / mag;
  return (n <= 1 ? 1 : n <= 2 ? 2 : n <= 2.5 ? 2.5 : n <= 5 ? 5 : 10) * mag;
}

export function renderLegend(host: HTMLElement, series: Series[]) {
  host.replaceChildren(...series.map((s) => {
    const item = document.createElement('span');
    item.className = 'lg-item';
    const sw = svgEl('svg', { width: 22, height: 10, 'aria-hidden': 'true' });
    sw.append(svgEl('line', { x1: 1, y1: 5, x2: 21, y2: 5, stroke: s.color, 'stroke-width': 2, 'stroke-linecap': 'round',
      ...(s.dashed ? { 'stroke-dasharray': '4 3' } : {}) }));
    item.append(sw, document.createTextNode(s.name));
    return item;
  }));
}

export function renderChart(host: HTMLElement, spec: ChartSpec) {
  const W = Math.max(320, Math.round(host.clientWidth || 720));
  const H = spec.height ?? 220;
  const m = { l: 58, r: 92, t: 12, b: 30 };
  const iw = W - m.l - m.r;
  const ih = H - m.t - m.b;
  const svg = svgEl('svg', { viewBox: `0 0 ${W} ${H}`, width: W, height: H, role: 'img', 'aria-label': spec.ariaLabel });
  svg.classList.add('lc-svg');

  const xs = spec.xs;
  const all = spec.series.flatMap((s) => s.values.filter((v): v is number => v !== null && Number.isFinite(v)));
  if (xs.length === 0 || all.length === 0) {
    svg.append(svgEl('text', { x: W / 2, y: H / 2, 'text-anchor': 'middle', class: 'lc-empty' }, 'Waiting for data…'));
    host.replaceChildren(svg);
    return;
  }
  const x0 = spec.xMin ?? Math.min(...xs);
  const x1 = spec.xMax ?? Math.max(...xs, x0 + 1);
  const sx = (x: number) => m.l + ((x - x0) / (x1 - x0)) * iw;

  // y scale
  let sy: (v: number) => number;
  let ticks: number[];
  if (spec.yLog) {
    const pos = all.filter((v) => v > 0);
    const lo = 10 ** Math.floor(Math.log10(Math.min(...pos, 1)));
    const hi = 10 ** Math.ceil(Math.log10(Math.max(...pos, lo * 10)));
    const l0 = Math.log10(lo);
    const l1 = Math.log10(hi);
    sy = (v) => m.t + ih - ((Math.log10(Math.max(v, lo)) - l0) / (l1 - l0)) * ih;
    ticks = [];
    for (let e = l0; e <= l1; e++) ticks.push(10 ** e);
  } else {
    const top = spec.yMax ?? Math.max(...all) * 1.08;
    const step = niceStep(top || 1, 4);
    const hi = Math.max(step, Math.ceil((top || 1) / step) * step);
    sy = (v) => m.t + ih - (v / hi) * ih;
    ticks = [];
    for (let v = 0; v <= hi + step / 2; v += step) ticks.push(v);
  }

  // step bands (ladder steps), alternate shading, label on top
  (spec.bands ?? []).forEach((b, i) => {
    const a = sx(Math.max(b.from, x0));
    const z = sx(Math.min(b.to, x1));
    if (z <= a) return;
    if (i % 2 === 1) svg.append(svgEl('rect', { x: a, y: m.t, width: z - a, height: ih, class: 'lc-band' }));
    if (z - a > 34) svg.append(svgEl('text', { x: (a + z) / 2, y: m.t + 10, 'text-anchor': 'middle', class: 'lc-band-label' }, b.label));
  });

  // grid and axes
  for (const t of ticks) {
    const y = sy(t);
    svg.append(svgEl('line', { x1: m.l, x2: m.l + iw, y1: y, y2: y, class: 'lc-grid' }));
    svg.append(svgEl('text', { x: m.l - 8, y: y + 4, 'text-anchor': 'end', class: 'lc-tick' }, spec.fmtY(t)));
  }
  const xStep = niceStep(x1 - x0, 6);
  for (let x = Math.ceil(x0 / xStep) * xStep; x <= x1; x += xStep) {
    svg.append(svgEl('text', { x: sx(x), y: H - 8, 'text-anchor': 'middle', class: 'lc-tick' }, spec.fmtX(x)));
  }
  svg.append(svgEl('line', { x1: m.l, x2: m.l + iw, y1: m.t + ih, y2: m.t + ih, class: 'lc-axis' }));

  // lines
  const ends: { y: number; s: Series; v: number; x: number }[] = [];
  for (const s of spec.series) {
    let d = '';
    let pen = false;
    let last: { x: number; y: number; v: number } | null = null;
    s.values.forEach((v, i) => {
      if (v === null || !Number.isFinite(v) || (spec.yLog && v <= 0)) { pen = false; return; }
      const x = sx(xs[i]);
      const y = sy(v);
      d += `${pen ? 'L' : 'M'}${x.toFixed(1)},${y.toFixed(1)}`;
      pen = true;
      last = { x, y, v };
    });
    if (!d) continue;
    svg.append(svgEl('path', { d, fill: 'none', stroke: s.color, 'stroke-width': 2, 'stroke-linejoin': 'round', 'stroke-linecap': 'round',
      ...(s.dashed ? { 'stroke-dasharray': '5 4' } : {}) }));
    if (last) ends.push({ ...(last as { x: number; y: number; v: number }), s });
  }

  // direct end labels, nudged apart
  ends.sort((a, b) => a.y - b.y);
  for (let i = 1; i < ends.length; i++) if (ends[i].y - ends[i - 1].y < 14) ends[i].y = ends[i - 1].y + 14;
  for (const e of ends) {
    svg.append(svgEl('circle', { cx: e.x, cy: sy(e.v), r: 4, fill: e.s.color, stroke: '#fff', 'stroke-width': 2 }));
    svg.append(svgEl('text', { x: m.l + iw + 8, y: e.y + 4, class: 'lc-end' }, `${e.s.name} ${spec.fmtY(e.v)}`));
  }

  // hover: crosshair + tooltip
  const cross = svgEl('line', { y1: m.t, y2: m.t + ih, class: 'lc-cross', visibility: 'hidden' });
  const dots = spec.series.map((s) => svgEl('circle', { r: 4, fill: s.color, stroke: '#fff', 'stroke-width': 2, visibility: 'hidden' }));
  svg.append(cross, ...dots);
  const hit = svgEl('rect', { x: m.l, y: m.t, width: iw, height: ih, fill: 'transparent' });
  svg.append(hit);
  const tip = document.createElement('div');
  tip.className = 'lc-tip';
  tip.hidden = true;

  const show = (clientX: number) => {
    const r = svg.getBoundingClientRect();
    const px = ((clientX - r.left) / r.width) * W;
    let best = 0;
    for (let i = 1; i < xs.length; i++) if (Math.abs(sx(xs[i]) - px) < Math.abs(sx(xs[best]) - px)) best = i;
    const x = sx(xs[best]);
    cross.setAttribute('x1', String(x));
    cross.setAttribute('x2', String(x));
    cross.setAttribute('visibility', 'visible');
    const rows: string[] = [`<strong>${spec.fmtX(xs[best])}</strong>`];
    spec.series.forEach((s, k) => {
      const v = s.values[best];
      if (v === null || !Number.isFinite(v)) { dots[k].setAttribute('visibility', 'hidden'); return; }
      dots[k].setAttribute('cx', String(x));
      dots[k].setAttribute('cy', String(sy(spec.yLog ? Math.max(v, 1e-9) : v)));
      dots[k].setAttribute('visibility', 'visible');
      rows.push(`<span class="lc-sw" style="background:${s.color}"></span>${s.name}: <b>${spec.fmtY(v)}</b>`);
    });
    tip.innerHTML = rows.join('<br>');
    tip.hidden = false;
    const left = (x / W) * r.width;
    tip.style.left = `${Math.min(left + 12, r.width - 190)}px`;
    tip.style.top = `${m.t}px`;
  };
  hit.addEventListener('pointermove', (ev) => show((ev as PointerEvent).clientX));
  hit.addEventListener('pointerleave', () => {
    tip.hidden = true;
    cross.setAttribute('visibility', 'hidden');
    dots.forEach((d) => d.setAttribute('visibility', 'hidden'));
  });

  host.replaceChildren(svg, tip);
}
