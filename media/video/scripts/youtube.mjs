// Drafts for review — titles, YouTube descriptions with chapter timestamps (each master's own timeline),
// LinkedIn posts — in EN and ES. NOTHING is uploaded or posted.
//   LANGS=en node scripts/youtube.mjs <out_dir>   → <out_dir>/zcbe-descriptions.md (default: English only)
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const out = process.argv[2] || resolve(here, 'build/out');
const s = JSON.parse(readFileSync(resolve(here, 'script.json'), 'utf8'));
const mmss = (t) => `${Math.floor(t / 60)}:${String(Math.floor(t % 60)).padStart(2, '0')}`;
const L = s.links;

const T = {
  en: {
    head: 'English master', chapters: 'Chapters', links: 'Links', try: 'Try the demo', wasm: 'The engine in your browser (WebAssembly)', code: 'Code, benchmarks and the results journal',
    note: 'Voice: synthetic (Kokoro-82M, af_heart). Subtitles: English and Spanish. No music.',
    li: (d) => `A 2012 Raspberry Pi (one 700 MHz core, 512 MB) prices a hotel in about 76 µs, with a complete contract model: rate plans, restrictions, allotment, offers, cancellation tiers.\n\nThe thesis: most of the cost of a hotel search is contention, not computation. Keep everything a search needs in the memory of one process, take the network, the database and the locks off the search path, and one laptop core serves ~1,600 searches per second over a 1,000-hotel destination.\n\n${d}-second video, the public demo (fictional hotels, synthetic data, test bookings only) and every measurement are open:\n${L.repo}\n${L.demo}\n\nWhat numbers does yours deliver?`,
  },
  es: {
    head: 'Máster en español', chapters: 'Capítulos', links: 'Enlaces', try: 'Prueba la demo', wasm: 'El motor en tu navegador (WebAssembly)', code: 'Código, benchmarks y el diario de resultados',
    note: 'Voz: sintética (Kokoro-82M, ef_dora). Subtítulos: español e inglés. Sin música.',
    li: (d) => `Una Raspberry Pi de 2012 (un núcleo a 700 MHz, 512 MB) cotiza un hotel en unos 76 µs, con un modelo de contratos completo: planes de tarifa, restricciones, cupos, ofertas, gastos de cancelación.\n\nLa tesis: la mayor parte del coste de una búsqueda de hoteles es contención, no cálculo. Mantén en la memoria de un proceso todo lo que necesita una búsqueda, quita la red, la base de datos y los locks del camino, y un núcleo de portátil sirve ~1.600 búsquedas por segundo sobre un destino de 1.000 hoteles.\n\nEl vídeo (${d} s), la demo pública (hoteles ficticios, datos sintéticos, solo reservas de prueba) y todas las medidas son abiertos:\n${L.repo}\n${L.demo}\n\n¿Qué cifras da el tuyo?`,
  },
};

let md = `# ZCBE video — titles and descriptions (DRAFT, for review; nothing is uploaded)\n`;
for (const lang of (process.env.LANGS || 'en').split(',')) {   // LANGS=en,es once a Spanish master is rendered
  const tlp = resolve(here, `build/${lang}/timeline.json`);
  if (!existsSync(tlp)) continue;
  const tl = JSON.parse(readFileSync(tlp, 'utf8'));
  const t = T[lang];
  const byId = Object.fromEntries(tl.scenes.map((x) => [x.id, x]));
  const chapters = s.youtubeChapters.filter((c) => byId[c.at]).map((c, i) => `${i === 0 ? '0:00' : mmss(byId[c.at].start)} ${c[lang]}`);
  const d = Math.round(tl.duration);
  md += `\n## ${t.head} — zcbe-${lang}.mp4 (${mmss(tl.duration)})\n\n**Title:** ${s.title[lang]}\n\n### YouTube description\n\n\`\`\`\n${s.hook[lang]}\n\n${s.about[lang]}\n\n${t.chapters}\n${chapters.join('\n')}\n\n${t.links}\n${t.try}: ${L.demo}\n${t.wasm}: ${L.wasm}\n${t.code}: ${L.repo}\n\n${t.note}\n\`\`\`\n\n### LinkedIn post\n\n\`\`\`\n${t.li(d)}\n\`\`\`\n`;
}
writeFileSync(resolve(out, 'zcbe-descriptions.md'), md);
console.log('descriptions', resolve(out, 'zcbe-descriptions.md'));
