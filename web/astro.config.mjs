import { defineConfig } from 'astro/config';

// Static site: every call to the engine happens from the browser (PUBLIC_API_BASE).
export default defineConfig({
  output: 'static',
  server: { port: 4321 },
});
