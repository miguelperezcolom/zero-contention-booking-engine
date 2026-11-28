# web: demo website (Astro)

Website of a **fictional** hotel chain ("ZCBE Hotels · demo") whose availability search runs on the
zero-contention engine through the `search-node` HTTP API (easytravelapi v2 draft).

Static Astro, no UI framework: plain TypeScript islands and CSS. Every call to the engine is made
by the browser to `PUBLIC_API_BASE`.

```bash
# 1. a search node (from the repository root)
mvn -B -DskipTests install && java -jar search-node/target/search-node.jar

# 2. the site
cd web && npm install && npm run dev      # http://localhost:4321
```

Money arrives as integer cents and is only formatted in the browser, never computed.
