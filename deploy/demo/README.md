# Public demo: search node on Kubernetes

What runs where:

| Piece | Where | URL |
|---|---|---|
| Website (`web/`, static Astro) | Netlify, project `zcbe-demo` | https://zcbe-demo.netlify.app |
| API through the site's proxy | Netlify rewrite `/api/*` (see `web/netlify.toml`) | https://zcbe-demo.netlify.app/api/v2/destinations |
| Search node (`search-node`) | Hetzner Kubernetes cluster (context `cloudfleet-hetzner`), namespace `zcbe-demo`, existing ingress-nginx + cert-manager | https://zcbe.ec1.mateu.io/v2/destinations |

The node holds the full synthetic benchmark catalog (1660 hotels; destinations of 10, 50, 100, 500
and 1000 hotels) and builds it at start-up (~30 s on a cx23).

## Limits and protection

- Pod: requests 500m CPU / 1 GiB, limits 1 CPU / 1 GiB; heap `-Xmx512m` (catalog ~220 MB).
- 2 worker threads behind a bounded queue of 64: past saturation the node answers 503 at once.
- `limit` capped at 100 hotels per page (`-Dzcbe.maxLimit`).
- 20 requests/s per client (`-Dzcbe.rateLimit`, 429). The client is Netlify's
  `X-Nf-Client-Connection-Ip`, else `X-Forwarded-For`; forgeable by direct callers, so it only stops
  casual abuse.
- Never shares a machine with a benchmark pod (`app: zcbe-bench` anti-affinity).
- No extra load balancer: the cluster's ingress (with its own LB) and a Let's Encrypt certificate.

## Redeploy the node

```bash
mvn -B clean install -DskipTests -pl search-node -am
docker buildx build --platform linux/amd64,linux/arm64 -f deploy/demo/Dockerfile \
    -t miguelperezcolom/zcbe-search-node:<tag> --push .
# bump the image tag in deploy/demo/search-node.yaml, then
kubectl --context cloudfleet-hetzner apply -f deploy/demo/search-node.yaml
```

Stop it (the autoscaler removes the machine once it is empty), and start it again:

```bash
kubectl --context cloudfleet-hetzner -n zcbe-demo scale deploy/search-node --replicas=0
kubectl --context cloudfleet-hetzner -n zcbe-demo scale deploy/search-node --replicas=1
```

Remove everything: `kubectl --context cloudfleet-hetzner delete namespace zcbe-demo`.

The website is redeployed separately: see `deploy/netlify/README.md`.
