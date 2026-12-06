import { defineConfig } from 'astro/config';

// Static site: every call to the engine happens from the browser (PUBLIC_API_BASE).
// Booking (phase 5) goes to the write side under /api/booking/*: in `npm run dev` the dev server
// proxies it to the backoffice (ZCBE_BACKOFFICE, default http://localhost:8090), so the browser
// sees one origin. In production Netlify proxies it to the public booking API (netlify.toml,
// deploy/demo/write-side.yaml).
const backoffice = process.env.ZCBE_BACKOFFICE ?? 'http://localhost:8090';
// Load-test panel (/load-test): in `npm run dev`, /load-api/* goes to a local `zcbe-load serve`
// (ZCBE_LOAD, default http://localhost:8091), so the page needs no CORS. In production the page
// calls PUBLIC_LOAD_API (a deployed `zcbe-load serve` with --cors-origin), or the URL typed in it.
const load = process.env.ZCBE_LOAD ?? 'http://localhost:8091';

export default defineConfig({
  output: 'static',
  server: { port: 4321 },
  vite: {
    server: {
      proxy: {
        '/api/booking': { target: backoffice, changeOrigin: true, rewrite: (path) => path.replace(/^\/api\/booking/, '') },
        '/load-api': { target: load, changeOrigin: true, rewrite: (path) => path.replace(/^\/load-api/, '') },
      },
    },
  },
});
