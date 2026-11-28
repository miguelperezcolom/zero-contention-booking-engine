#!/bin/sh
# Experiment b (run from the laptop): N shards loaded, the Java router (port 8080) and nginx
# (port 8090, config written by the Router from the same map) on the n<N>.txt map. Same
# destination sequence direct (client-side routing), through the Java router and through nginx.
#   run-b.sh N OVERHEAD_RATE SAT_RATES...
K="kubectl --context cloudfleet-hetzner -n zcbe-shard"
S='25,100,400*24'
n=$1; o=$2; shift 2
att() { $K exec loadgen -- sh -c "cd /work && ./attack.sh $*"; }
$K exec loadgen -- sh -c "cd /work && sed 's/router.zcbe:8080/router.zcbe:8090/' n${n}router.txt > n${n}nginx.txt"
for via in direct router nginx; do
  att warm-n${n}$via n${n}$via.txt "$S" 30 300 > /dev/null
done
for via in direct router nginx; do
  att lat-n${n}$via n${n}$via.txt "$S" 60 "$o"
done
for via in direct router nginx; do
  att sat-n${n}$via n${n}$via.txt "$S" 15 "$@"
done
echo DONE-n$n
