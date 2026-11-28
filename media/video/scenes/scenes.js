// This video's HTML scenes, in the Mateu reel's visual language. A view is (root, scene, H) => draw(t),
// where t is seconds into the scene; every animation is a pure function of t (deterministic rendering).
// Numbers on screen come from strings.<lang>.json; their sources are listed in FACTS.md.
(() => {
  /** A moment inside cue i, as a fraction of its spoken length (to land on a word). */
  const inCue = (sc, i, f) => { const c = sc.cues[Math.min(i, sc.cues.length - 1)]; return c ? c.start + (c.end - c.start) * f : 0; };

  window.VIEWS = Object.assign(window.VIEWS || {}, {
    /** The Raspberry Pi: the user's two photos under a slow camera, the figures beside them. */
    photo(root, sc, H) {
      const { el, css, S, rich, rise, seg, lerp, eio, D, at } = H;
      const g = { x: 110, y: 100, w: 880, h: 880 };
      const frame = el('div', 'photo', null, root); css(frame, { left: g.x, top: g.y, width: g.w, height: g.h });
      const imgs = [
        { src: D.images.piFront, w: 1080, h: 1130, from: { z: 1.0, fx: 0.5, fy: 0.55 }, to: { z: 1.16, fx: 0.44, fy: 0.72 } },
        { src: D.images.piBack, w: 1080, h: 720, from: { z: 1.12, fx: 0.42, fy: 0.5 }, to: { z: 1.0, fx: 0.5, fy: 0.5 } },
      ].map((p) => { const e = el('img', null, null, frame); e.src = p.src; css(e, { width: p.w, height: p.h }); return { ...p, e }; });
      const place = (p, q) => {
        const cover = Math.max(g.w / p.w, g.h / p.h);
        const z = lerp(p.from.z, p.to.z, q) * cover, fx = lerp(p.from.fx, p.to.fx, q) * p.w, fy = lerp(p.from.fy, p.to.fy, q) * p.h;
        const tx = Math.min(0, Math.max(g.w - p.w * z, g.w / 2 - fx * z)), ty = Math.min(0, Math.max(g.h - p.h * z, g.h / 2 - fy * z));
        p.e.style.transform = `translate(${tx}px, ${ty}px) scale(${z})`;
      };
      const side = el('div', 'abs', null, root); css(side, { left: 1080, top: 150, width: 760 });
      const eb = el('div', 'eyebrow', H.esc(S('pi.eyebrow')), side);
      const chips = el('div', null, null, side); css(chips, { display: 'flex', gap: '18px', marginTop: 34 });
      const cs = ['pi.c1', 'pi.c2', 'pi.c3'].map((k) => el('span', 'chip', H.esc(S(k)), chips));
      const big = el('div', null, null, side); css(big, { marginTop: 70 });
      const num = el('div', null, '', big); css(num, { fontFamily: 'var(--mono)', fontWeight: 800, fontSize: 150, lineHeight: 1, color: 'var(--amber)', letterSpacing: '-.03em' });
      const bigSub = el('div', 'lead', rich(S('pi.bigSub')), big); css(bigSub, { fontSize: 30, marginTop: 14 });
      const qps = el('div', null, null, side); css(qps, { marginTop: 56 });
      const qn = el('div', null, H.esc(S('pi.qps')), qps); css(qn, { fontFamily: 'var(--mono)', fontWeight: 700, fontSize: 64, color: 'var(--azure)' });
      const qs = el('div', 'lead', H.esc(S('pi.qpsSub')), qps); css(qs, { fontSize: 30, marginTop: 8 });
      const src = el('div', null, H.esc(S('pi.src')), root); css(src, { position: 'absolute', left: 1080, bottom: 70, fontFamily: 'var(--mono)', fontSize: 20, color: 'var(--faint)' });
      const target = parseFloat(S('pi.big'));
      const unit = S('pi.big').replace(/^[\d.,]+\s*/, '');
      return (t) => {
        const swap = at(sc, 'c1') + 0.3;                      // front → back, as the figures start
        const x = seg(t, swap, swap + 1.0);
        place(imgs[0], eio(seg(t, 0, swap + 1.0)));
        place(imgs[1], eio(seg(t, swap, sc.dur)));
        imgs[0].e.style.opacity = 1; imgs[1].e.style.opacity = x;
        rise(eb, t, 0.3);
        cs.forEach((c, i) => rise(c, t, inCue(sc, 0, [0.5, 0.62, 0.8][i]), 16, 0.35));
        const v = rise(big, t, inCue(sc, 1, 0.55));
        num.textContent = `${Math.round(target * eio(seg(t, inCue(sc, 1, 0.55), inCue(sc, 1, 0.55) + 0.9)))} ${unit}`;
        if (v === 0) num.textContent = '';
        rise(qps, t, inCue(sc, 2, 0.3));
        rise(src, t, inCue(sc, 1, 0.6), 8);
      };
    },

    /** The thesis: the usual search path loses its network, database and locks; compute stays, in memory. */
    thesis(root, sc, H) {
      const { el, css, S, rich, rise, seg, lerp, eio, eout, vis } = H;
      const top = el('div', 'abs', null, root); css(top, { left: 150, top: 150, width: 1620 });
      const eb = el('div', 'eyebrow', H.esc(S('thesis.eyebrow')), top);
      const h = el('h1', null, rich(S('thesis.title')), top); css(h, { fontSize: 104, marginTop: 34 });
      const Y = 610, BW = 250, BH = 120;
      const lane = el('div', 'abs', null, root); css(lane, { left: 0, top: 0, width: 1920, height: 1080 });
      const line = el('div', 'abs', null, lane); css(line, { top: Y + BH / 2 - 2, height: 4, background: 'linear-gradient(90deg, var(--azure-dim), var(--azure))', borderRadius: 4 });
      const box = (key, cls) => { const e = el('div', 'node ' + cls, `<div class="t">${H.esc(S(key))}</div>`, lane); css(e, { top: Y, width: BW, height: BH, display: 'flex', alignItems: 'center', justifyContent: 'center', textAlign: 'center' }); return e; };
      const req = el('span', 'chip az', H.esc(S('thesis.req')), lane); css(req, { position: 'absolute', top: Y + 30 });
      const res = el('span', 'chip good', H.esc(S('thesis.res')), lane); css(res, { position: 'absolute', top: Y + 30 });
      const obs = ['thesis.net', 'thesis.db', 'thesis.lock'].map((k) => {
        const e = box(k, ''); e.style.borderColor = 'rgba(255,117,151,.5)';
        const x = el('div', 'abs', '', e); css(x, { left: 18, right: 18, top: BH / 2 - 3, height: 5, background: 'var(--pink)', borderRadius: 4, transformOrigin: '0 50%' });
        return { e, x };
      });
      const cpu = box('thesis.cpu', 'good');
      const mem = el('div', 'abs', null, lane); css(mem, { top: Y - 40, height: BH + 80, borderRadius: 30, border: '3px solid var(--azure)', boxShadow: '0 0 80px -20px rgba(76,178,255,.7)' });
      const memL = el('div', 'abs', H.esc(S('thesis.mem')), lane); css(memL, { top: Y + BH + 70, width: 900, textAlign: 'center', whiteSpace: 'nowrap', fontFamily: 'var(--mono)', fontSize: 32, color: 'var(--azure)' });
      // Word times inside cue 1 ("… no network, no database, no locks on the search path").
      const tx = [0.58, 0.68, 0.78];
      return (t) => {
        rise(eb, t, 0.2); rise(h, t, 0.45, 26, 0.6);
        const a0 = H.at(sc, 'c0') + 1.2;
        const laneV = vis(t, a0, 1e9, 0.6); lane.style.opacity = laneV;
        // collapse: once all three are struck, they go and the lane closes up around compute
        const strike = tx.map((f) => seg(t, inCue(sc, 1, f), inCue(sc, 1, f) + 0.35));
        const gone = tx.map((f) => eio(seg(t, inCue(sc, 1, f) + 0.5, inCue(sc, 1, f) + 1.1)));
        const memIn = eio(seg(t, inCue(sc, 1, tx[2]) + 0.7, inCue(sc, 1, tx[2]) + 1.4));
        const ws = [...gone.map((q) => (BW + 50) * (1 - q)), BW + 50];
        const total = 270 + ws.reduce((a, b) => a + b, 0) + 40 + 200;
        let x = (1920 - total) / 2;
        css(req, { left: x }); x += 270;
        obs.forEach((o, i) => { css(o.e, { left: x }); o.e.style.opacity = 1 - gone[i]; o.e.style.transform = `scale(${1 - 0.25 * gone[i]})`; o.x.style.transform = `scaleX(${eout(strike[i])})`; x += ws[i]; });
        css(cpu, { left: x });
        css(mem, { left: x - 40, width: BW + 80 }); mem.style.opacity = memIn; mem.style.transform = `scale(${lerp(1.15, 1, memIn)})`;
        css(memL, { left: x + BW / 2 - 450 }); memL.style.opacity = memIn; memL.style.transform = `translateY(${(1 - memIn) * 16}px)`;
        x += BW + 90;
        css(res, { left: x });
        const l0 = (1920 - total) / 2 + 150; css(line, { left: l0, width: x + 20 - l0 });
      };
    },

    /** Time per hotel, log scale: the article's chart, redrawn and animated with the same numbers. */
    chart(root, sc, H) {
      const { el, css, S, rich, rise, seg, eio, vis } = H;
      const top = el('div', 'abs', null, root); css(top, { left: 150, top: 110, width: 1620 });
      const eb = el('div', 'eyebrow', H.esc(S('chart.eyebrow')), top);
      const sub = el('div', 'lead', H.esc(S('chart.sub')), top); css(sub, { fontSize: 28, marginTop: 22, fontFamily: 'var(--mono)' });
      const X0 = 760, X1 = 1760, DEC = (X1 - X0) / 4;            // 0.1 µs … 1 ms
      const xOf = (us) => X0 + (Math.log10(us) + 1) * DEC;
      const plot = el('div', 'abs', null, root); css(plot, { left: 0, top: 0, width: 1920, height: 1080 });
      const ticks = [['0.1 µs', 0.1], ['1 µs', 1], ['10 µs', 10], ['100 µs', 100], ['1 ms', 1000]].map(([l, v]) => {
        const g = el('div', 'abs', null, plot); css(g, { left: xOf(v) - 1, top: 330, width: 2, height: 560, background: 'var(--line)' });
        const lb = el('div', 'abs', l, plot); css(lb, { left: xOf(v) - 80, width: 160, top: 905, textAlign: 'center', fontFamily: 'var(--mono)', fontSize: 24, color: 'var(--muted)' });
        return [g, lb];
      });
      const rows = [['chart.r1', 'chart.r1s', 0.4, '0.4 µs', 0.2], ['chart.r2', 'chart.r2s', 0.81, '0.81 µs', 0.45], ['chart.r3', 'chart.r3s', 76, '76 µs', 0.8]].map(([k, ks, v, label, f], i) => {
        const y = 420 + i * 180, pi = i === 2;
        const name = el('div', 'abs', `<div style="font-family:var(--mono);font-weight:700;font-size:34px;color:${pi ? 'var(--ink)' : '#cfe0e2'}">${H.esc(S(k))}</div><div class="lead" style="font-size:24px;margin-top:6px">${H.esc(S(ks))}</div>`, plot);
        css(name, { left: 150, top: y - 40, width: 580 });
        const bar = el('div', 'abs', null, plot); css(bar, { left: X0, top: y - 3, height: 6, borderRadius: 6, background: pi ? 'var(--amber)' : 'var(--azure-dim)' });
        const dot = el('div', 'abs', null, plot); css(dot, { top: y - 20, width: 40, height: 40, borderRadius: '50%', background: pi ? 'var(--amber)' : 'var(--azure)', boxShadow: pi ? '0 0 40px rgba(246,178,60,.6)' : '0 0 30px rgba(76,178,255,.45)' });
        const val = el('div', 'abs', label, plot); css(val, { top: y - 74, fontFamily: 'var(--mono)', fontWeight: 700, fontSize: 34, color: pi ? 'var(--amber)' : 'var(--ink)' });
        return { name, bar, dot, val, v, a: inCue(sc, 0, f) };
      });
      const tg = el('div', 'abs', null, plot); css(tg, { left: xOf(200) - 2, top: 330, width: 0, height: 560, borderLeft: '4px dashed var(--good)' });
      const tl = el('div', 'abs', H.esc(S('chart.target')), plot); css(tl, { left: xOf(200) - 170, top: 286, width: 340, textAlign: 'center', fontFamily: 'var(--mono)', fontSize: 28, color: 'var(--good)' });
      const src = el('div', 'abs', H.esc(S('chart.src')), root); css(src, { left: 150, bottom: 60, fontFamily: 'var(--mono)', fontSize: 20, color: 'var(--faint)' });
      return (t) => {
        rise(eb, t, 0.2); rise(sub, t, 0.45);
        const axis = vis(t, 0.6, 1e9, 0.6); ticks.forEach(([g, l]) => { g.style.opacity = axis; l.style.opacity = axis; });
        rows.forEach((r) => {
          rise(r.name, t, r.a - 0.5, 14);
          const q = eio(seg(t, r.a, r.a + 1.0));
          const x = r.v ? X0 + (xOf(r.v) - X0) * q : X0;
          css(r.bar, { width: Math.max(0, x - X0) }); r.bar.style.opacity = q > 0 ? 1 : 0;
          css(r.dot, { left: x - 20 }); r.dot.style.opacity = q > 0 ? 1 : 0;
          css(r.val, { left: xOf(r.v) - 70 }); r.val.style.opacity = seg(t, r.a + 0.7, r.a + 1.1);
        });
        const tq = vis(t, H.at(sc, 'c1') + 0.1, 1e9, 0.5);
        tg.style.opacity = tq; tl.style.opacity = tq; tg.style.transform = `scaleY(${eio(tq)})`; tg.style.transformOrigin = '0 0';
        rise(src, t, 1.0, 6);
      };
    },

    /** The whole system: reads in memory, writes through events (the article's diagram, redrawn). */
    arch(root, sc, H) {
      const { el, css, S, rise, seg, lerp, eio, vis, at } = H;
      const head = el('div', 'abs', null, root); css(head, { left: 110, top: 46, width: 1060 });
      const eb = el('div', 'eyebrow', H.esc(S('arch.eyebrow')), head);
      const ti = el('h2', null, H.esc(S('arch.title')), head); css(ti, { fontSize: 40, marginTop: 20, whiteSpace: 'nowrap' });
      const group = (x, y, w, h, key, color) => { const g = el('div', 'group', `<div class="gl" style="color:${color}">${H.esc(S(key))}</div>`, root); css(g, { left: x, top: y, width: w, height: h, borderColor: color === 'var(--azure)' ? 'rgba(76,178,255,.35)' : 'rgba(246,178,60,.35)' }); return g; };
      const node = (x, y, w, h, k, cls = '') => { const n = el('div', 'node ' + cls, `<div class="t">${H.esc(S(k))}</div><div class="s">${H.esc(S(k + 'S'))}</div>`, root); css(n, { left: x, top: y, width: w, height: h, padding: '14px 22px' }); return n; };
      const gRead = group(1180, 150, 640, 470, 'arch.group', 'var(--azure)');
      const gWrite = group(110, 800, 1710, 255, 'arch.write', 'var(--amber)');
      const N = {
        browser: node(110, 190, 420, 115, 'arch.browser'),
        site: node(640, 190, 420, 115, 'arch.site'),
        http: node(1220, 190, 560, 115, 'arch.http'),
        catalog: node(1220, 330, 560, 115, 'arch.catalog', 'az'),
        feed: node(1220, 470, 560, 115, 'arch.feed'),
        kafka: node(1220, 655, 560, 105, 'arch.kafka'),
        bo: node(150, 830, 470, 100, 'arch.bo', 'amb'),
        api: node(660, 830, 470, 100, 'arch.api', 'amb'),
        ec: node(1170, 830, 470, 100, 'arch.ec'),
        pg: node(150, 948, 1490, 92, 'arch.pg', 'amb'),
      };
      N.pg.style.padding = '10px 22px'; N.pg.querySelector('.s').style.marginTop = '2px';
      const NS = 'http://www.w3.org/2000/svg';
      const svg = document.createElementNS(NS, 'svg'); svg.setAttribute('width', 1920); svg.setAttribute('height', 1080);
      css(svg, { position: 'absolute', left: 0, top: 0, pointerEvents: 'none', overflow: 'visible' }); root.appendChild(svg);
      const path = (pts, color = '#2b6f9e') => {
        const p = document.createElementNS(NS, 'path');
        p.setAttribute('d', 'M' + pts.map((q) => q.join(' ')).join(' L'));
        p.setAttribute('fill', 'none'); p.setAttribute('stroke', color); p.setAttribute('stroke-width', 4); p.setAttribute('stroke-linejoin', 'round');
        svg.appendChild(p); const len = p.getTotalLength(); p.style.strokeDasharray = len; p.style.strokeDashoffset = len;
        return { p, len, pts };
      };
      const A = {
        a1: path([[530, 247], [640, 247]]),
        a2: path([[1060, 247], [1220, 247]]),
        a3: path([[1500, 305], [1500, 330]]),
        a4: path([[1500, 470], [1500, 445]]),
        a5: path([[1500, 655], [1500, 585]]),
        a6: path([[1640, 992], [1870, 992], [1870, 707], [1780, 707]], '#9a7430'),
        a7: path([[385, 930], [385, 950]], '#9a7430'),
        a8: path([[850, 305], [850, 830]], '#9a7430'),
        a9: path([[895, 930], [895, 950]], '#9a7430'),
        a10: path([[1130, 880], [1170, 880]]),
      };
      const label = (k, x, y, color) => { const l = el('div', 'abs', H.esc(S(k)), root); css(l, { left: x, top: y, fontFamily: 'var(--mono)', fontSize: 22, color }); return l; };
      const lS = label('arch.lSearch', 1078, 207, 'var(--azure)'), lB = label('arch.lBook', 870, 540, 'var(--amber)'), lR = label('arch.lRelay', 1650, 765, 'var(--amber)');
      // packets travelling along a route (a list of paths), as dots
      const dot = (color) => { const d = document.createElementNS(NS, 'circle'); d.setAttribute('r', 11); d.setAttribute('fill', color); d.style.filter = `drop-shadow(0 0 10px ${color})`; svg.appendChild(d); return d; };
      const routeAt = (route, q) => {
        const total = route.reduce((s, r) => s + r.len, 0); let d = q * total;
        for (const r of route) { if (d <= r.len) { const pt = r.p.getPointAtLength(d); return [pt.x, pt.y]; } d -= r.len; }
        const last = route[route.length - 1], pt = last.p.getPointAtLength(last.len); return [pt.x, pt.y];
      };
      // the Postgres → Kafka leg runs inside the Postgres box first (from the Backoffice column)
      const pgRun = path([[385, 992], [1640, 992]], 'transparent');
      const packets = [
        { d: dot('#4cb2ff'), route: [A.a1, A.a2, A.a3], a: () => at(sc, 'c0') + 0.6, dur: 1.6 },
        { d: dot('#f6b23c'), route: [A.a7, pgRun, A.a6, A.a5, A.a4], a: () => inCue(sc, 1, 0.12), dur: 4.2 },
        { d: dot('#f6b23c'), route: [A.a8, A.a9], a: () => at(sc, 'end-2.0'), dur: 1.3 },
      ];
      // read side with cue 0, the event path with cue 1, the bookings path (test bookings) as it ends
      const appear = [
        [gRead, 0.3], [N.browser, 0.3], [A.a1, 0.6], [N.site, 0.6], [A.a2, 0.9], [lS, 1.0], [N.http, 1.0], [A.a3, 1.2], [N.catalog, 1.2], [N.feed, 1.4], [A.a4, 1.5],
        [gWrite, 'c1-0.4'], [N.bo, 'c1-0.3'], [A.a7, 'c1'], [N.pg, 'c1'], [N.api, 'c1+0.2'], [N.ec, 'c1+0.4'], [A.a9, 'c1+0.4'], [A.a10, 'c1+0.6'],
        [A.a6, 'c1+1.2'], [lR, 'c1+1.5'], [N.kafka, 'c1+1.6'], [A.a5, 'c1+2.2'],
        [A.a8, 'end-2.6'], [lB, 'end-2.3'],
      ].map(([e, a]) => ({ e, a: () => at(sc, a) }));
      return (t) => {
        rise(eb, t, 0.1); rise(ti, t, 0.25);
        for (const { e, a } of appear) {
          if (e.p) { const q = eio(seg(t, a(), a() + 0.6)); e.p.style.strokeDashoffset = e.len * (1 - q); }
          else rise(e, t, a(), 14, 0.45);
        }
        for (const pk of packets) {
          const a = pk.a(), q = seg(t, a, a + pk.dur), on = t >= a && t <= a + pk.dur + 0.3;
          const [x, y] = routeAt(pk.route, eio(q));
          pk.d.setAttribute('cx', x); pk.d.setAttribute('cy', y); pk.d.style.opacity = on ? vis(t, a, a + pk.dur + 0.3, 0.15, 0.3) : 0;
        }
        // the catalog lights up when the event lands (swap)
        const land = inCue(sc, 1, 0.12) + 4.2, glow = vis(t, land, land + 1.4, 0.15, 0.8);
        N.catalog.style.background = `rgba(76,178,255,${0.08 + 0.25 * glow})`;
      };
    },

    /** Close: the challenge, the links. */
    closing(root, sc, H) {
      const { el, css, S, rich, rise, D } = H;
      const box = el('div', 'abs', null, root); css(box, { left: 0, right: 0, top: 210, textAlign: 'center' });
      const logo = el('div', null, `<img src="${D.images.mark}" width="120" height="120">`, box);
      css(logo, { filter: 'drop-shadow(0 0 40px rgba(76,178,255,.35))' });
      const q = el('h1', null, rich(S('close.q')), box); css(q, { fontSize: 96, marginTop: 40, padding: '0 140px' });
      const line = el('div', 'lead', H.esc(S('close.line')), box); css(line, { marginTop: 30, fontFamily: 'var(--mono)', fontSize: 30 });
      const links = el('div', null, null, box); css(links, { marginTop: 56, display: 'flex', gap: '22px', justifyContent: 'center', flexWrap: 'wrap', padding: '0 100px' });
      const l1 = el('span', 'chip az', H.esc(S('close.repo')), links), l2 = el('span', 'chip amb', H.esc(S('close.demo')), links);
      const note = el('div', null, H.esc(S('close.note')), box); css(note, { marginTop: 60, fontFamily: 'var(--mono)', fontSize: 22, color: 'var(--faint)' });
      return (t) => { [[logo, 0.1], [q, 0.3], [line, 1.0], [l1, 1.4], [l2, 1.6], [note, 2.0]].forEach(([e, a]) => rise(e, t, a, 20, 0.6)); };
    },

    /** The thumbnail (a still at 1920x1080, scaled to 1280x720). */
    thumb(root, sc, H) {
      const { el, css, S, rich, D } = H;
      const frame = el('div', 'photo', `<img src="${D.images.piFront}" style="width:1080px;height:1130px;transform:translate(-120px,-260px) scale(1.05)">`, root);
      css(frame, { left: 1080, top: 90, width: 740, height: 900, transform: 'rotate(2deg)' });
      const brand = el('div', 'eyebrow', H.esc(S('thumb.brand')), root); css(brand, { position: 'absolute', left: 110, top: 130, fontSize: 30 });
      const big = el('div', null, '76 µs', root); css(big, { position: 'absolute', left: 100, top: 260, fontFamily: 'var(--mono)', fontWeight: 800, fontSize: 250, lineHeight: 1, color: 'var(--amber)', letterSpacing: '-.04em', textShadow: '0 0 60px rgba(246,178,60,.35)' });
      const h = el('h1', null, rich(S('thumb.title')), root); css(h, { position: 'absolute', left: 110, top: 560, width: 900, fontSize: 84 });
      const sub = el('div', 'lead', H.esc(S('thumb.sub')), root); css(sub, { position: 'absolute', left: 114, top: 790, width: 900, fontFamily: 'var(--mono)', fontSize: 40, color: 'var(--azure)' });
      return () => {};
    },
  });
})();
