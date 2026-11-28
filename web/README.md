# web: demo website (Astro)

Website of a **fictional** hotel chain ("ZCBE Hotels · demo") whose availability search runs on the
zero-contention engine through the `search-node` HTTP API (easytravelapi v2 draft).

Static Astro, no UI framework: plain TypeScript islands and CSS.

| Page | What it does |
|---|---|
| `/` , `/search` | Availability search, results with the cheapest option per hotel, per-night breakdown (valuation) |
| `/performance` | Runs N searches with random dates against destinations of 10 / 100 / 1000 hotels and compares the server-side compute time (`meta.computeNanos`) and the browser round trip |
| `/try-in-your-browser` | The engine compiled to WebAssembly, running in the tab. Shows "coming soon" until the wasm package is dropped in (see below) |

```bash
# 1. a search node (from the repository root)
mvn -B -DskipTests install && java -jar search-node/target/search-node.jar

# 2. the site
cd web && npm install && npm run dev      # http://localhost:4321, calls http://localhost:8080
```

API base: `PUBLIC_API_BASE` if set; otherwise `http://localhost:8080` in dev and `/api` in a production
build (Netlify proxies `/api/*` to the search node, see `netlify.toml` and `deploy/netlify/README.md`).

Money arrives as integer cents and is only formatted in the browser, never computed.

## Dropping in the WebAssembly engine

`/try-in-your-browser` looks for `/wasm/manifest.json` at runtime. Nothing else needs to change: copy the
package into `web/public/wasm/`, add the manifest, rebuild and deploy.

```
web/public/wasm/
  manifest.json          # required
  zcbe_wasm.js           # ES module (e.g. wasm-pack --target web output)
  zcbe_wasm_bg.wasm
  catalog.bin            # optional: catalog bytes handed to loadCatalog
```

```json
{
  "module": "zcbe_wasm.js",
  "catalog": "catalog.bin",
  "firstDate": "2027-01-01",
  "destinations": [{ "id": 0, "name": "Bahía Lumen", "hotels": 10 }]
}
```

The page then does, in this order:

1. `const m = await import('/wasm/' + manifest.module)`; if `m.default` is a function it is awaited
   first (wasm-bindgen `init`).
2. `await m.loadCatalog(bytes)`: `bytes` is a `Uint8Array` of `manifest.catalog`, or `undefined` when
   the module generates the catalog itself. It may return `{ destinations, firstDate }`, used when the
   manifest does not list them.
3. `await m.search({ destination, checkin, checkout, occupancy })` with ISO dates and the same
   occupancy syntax as the HTTP API (`2`, `2-6`, ...). Whatever it returns is shown as JSON, so ideally
   it mirrors `/v2/hotel/available` (`hotels`, `meta.hotelsEvaluated`, `meta.computeNanos`).
4. `await m.bench({ destination, checkin, checkout, occupancy, iterations })`: shown as JSON, e.g.
   `{ iterations, totalNanos, nanosPerSearch, nanosPerHotel }`.
