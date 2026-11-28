#!/usr/bin/env bash
# Quick vegeta ladder against the Rust node (same method as docs/results/http/run-preliminary.sh,
# 10 s per rate). Usage: ./http-bench.sh [port] [search-threads]. Needs vegeta and the golden data.
set -euo pipefail
cd "$(dirname "$0")"
PORT="${1:-18181}"
THREADS="${2:-1}"
OUT="${OUT:-target/http}"
mkdir -p "$OUT"
cargo build --release --bins >/dev/null 2>&1
./target/release/targets 1 5000 "http://localhost:$PORT" > "$OUT/d100.txt"
./target/release/targets 2 5000 "http://localhost:$PORT" > "$OUT/d1000.txt"
./target/release/node --port "$PORT" --threads "$THREADS" --queue 128 > "$OUT/node.log" 2>&1 &
NODE=$!
trap 'kill $NODE' EXIT
sleep 2
cd "$OUT"
vegeta attack -targets=d100.txt -rate=300 -duration=5s > /dev/null
vegeta attack -targets=d1000.txt -rate=100 -duration=5s > /dev/null
echo "load before: $(uptime)"
for spec in "d100 2000" "d100 8000" "d100 12000" "d100 20000" "d100 30000" "d1000 500" "d1000 1000" "d1000 1500" "d1000 3000" "d100 2000"; do
  set -- $spec
  sleep "${PAUSE:-20}"   # let TIME_WAIT sockets of the previous rate expire (client port exhaustion)
  vegeta attack -targets=$1.txt -rate=$2 -duration=10s -timeout=5s -max-body=0 > r-$1-$2.bin
  printf "%-6s %5s/s  " $1 $2
  vegeta report -type=json r-$1-$2.bin | python3 -c "
import json,sys; r=json.load(sys.stdin); l=r['latencies']; c=r['status_codes']
print('200:%5.1f%%  503: %5.1f%%  other: %4.1f%%  ok/s %6.0f  p50 %6.2f ms  p99 %7.2f ms  KB/resp %5.1f' % (100*c.get('200',0)/r['requests'], 100*c.get('503',0)/r['requests'], 100*(r['requests']-c.get('200',0)-c.get('503',0))/r['requests'], r['throughput'], l['50th']/1e6, l['99th']/1e6, r['bytes_in']['mean']/1024))"
  rm -f r-$1-$2.bin
done
echo "load after: $(uptime)"
