#!/bin/sh
# Run from the laptop: point the Java router and nginx (router pod) at /work/<MAP>.txt.
#   switch-map.sh MAP
K="kubectl --context cloudfleet-hetzner -n zcbe-shard"
$K exec -c java router -- java -Dzcbe.port=8090 -Dzcbe.shards=/work/$1.txt \
  -Dzcbe.router.destinationsUpstream=127.0.0.1:8080 -Dzcbe.router.nginx=/conf/nginx.conf \
  -cp /work/search-node.jar io.mateu.zcbe.node.Router
$K exec -c java router -- sh /work/router.sh /work/$1.txt
$K exec -c nginx router -- nginx -c /conf/nginx.conf -s reload
