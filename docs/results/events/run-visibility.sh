#!/usr/bin/env bash
# Phase 4 over Kafka: visibility latency backoffice commit -> search node serving the new version.
# Prerequisites: mvn -q clean install (shaded search-node.jar, backoffice jar) and
#   docker compose -f deploy/local/docker-compose.yml up -d        (postgres :5433, kafka :9094)
# Env: PG (jdbc url), KAFKA, BO_PORT, NODE_PORT, ROUNDS, OUT (directory for logs)
set -euo pipefail
cd "$(dirname "$0")/../../.."
PG=${PG:-jdbc:postgresql://localhost:5433/zcbe}
KAFKA=${KAFKA:-localhost:9094}
BO_PORT=${BO_PORT:-8090}
NODE_PORT=${NODE_PORT:-8080}
ROUNDS=${ROUNDS:-300}
OUT=${OUT:-$(mktemp -d)}

java -jar backoffice/target/backoffice-0.1.0-SNAPSHOT.jar --server.port=$BO_PORT --spring.datasource.url=$PG \
    --zcbe.kafka=$KAFKA > "$OUT/backoffice.log" 2>&1 &
BO=$!
trap 'kill $BO ${NODE:-} 2>/dev/null || true' EXIT
until grep -q "Started BackofficeApplication" "$OUT/backoffice.log"; do
  grep -q "APPLICATION FAILED\|Application run failed" "$OUT/backoffice.log" && { echo "backoffice failed, see $OUT/backoffice.log"; exit 1; }
  sleep 1
done
# bootstrap the snapshot topic (idempotent: nodes keep the newest version)
curl -s -XPOST localhost:$BO_PORT/api/events/republish-all; echo

for kind in inventory snapshot; do
  java -Dzcbe.kafka=$KAFKA -Dzcbe.port=$NODE_PORT -Dzcbe.threads=2 -Dzcbe.feed.log=false \
      -jar search-node/target/search-node.jar > "$OUT/node-$kind.log" 2>&1 &
  NODE=$!
  until grep -q "listening" "$OUT/node-$kind.log"; do sleep 0.5; done
  grep "feed:" "$OUT/node-$kind.log"
  java -cp search-node/target/search-node.jar io.mateu.zcbe.node.VisibilityBench \
      backoffice=http://localhost:$BO_PORT node=http://localhost:$NODE_PORT kind=$kind rounds=$ROUNDS warmup=30 2>&1 | grep -v WARNING
  kill $NODE; wait $NODE 2>/dev/null || true
done
