# Demo website on Netlify

Netlify project `zcbe-demo` → https://zcbe-demo.netlify.app (static build of `web/`).

`web/netlify.toml` proxies `/api/*` to the search node (`https://zcbe.ec1.mateu.io`, see
`deploy/demo/README.md`) with a status-200 rewrite, and the production build calls `/api`. The browser
only ever talks HTTPS to Netlify: no CORS, no mixed content. To point the site at another node, change
the `to =` of that rewrite and redeploy.

## Deploy (from the repository root)

```bash
npx netlify-cli status                    # must show a logged-in user; otherwise: npx netlify-cli login
cd web
npm ci && npm run build
npx netlify-cli deploy --prod --dir dist --no-build --site zcbe-demo
```

Run the deploy from `web/` so the CLI picks up `web/netlify.toml` (the proxy rule).

First time only (already done): `npx netlify-cli sites:create --name zcbe-demo --disable-linking`.

Git-based builds are optional: in the Netlify UI, link the repository with base directory `web`;
`netlify.toml` already holds the build command and publish directory.

## WebAssembly engine

To enable `/try-in-your-browser`, copy the wasm package and a `manifest.json` into `web/public/wasm/`
(contract in `web/README.md`), then build and deploy as above.
