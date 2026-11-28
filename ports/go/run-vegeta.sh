#!/usr/bin/env bash
# Quick HTTP load test of the Go node with vegeta (open model, constant rate), same shape as
# docs/results/http/run-preliminary.sh. Start the node first:
#   go run ./cmd/zcbe-node -port 18190 -procs 1 -workers 1
# Usage: ./run-vegeta.sh [port] [seconds per rate]
set -euo pipefail
cd "$(dirname "$0")"
PORT=${1:-18190}
SECS=${2:-15}
OUT=${OUT:-$(mktemp -d)}
go run ./cmd/zcbe-node -targets 1 -n 5000 -host http://localhost:$PORT > "$OUT/d100.txt"
go run ./cmd/zcbe-node -targets 2 -n 5000 -host http://localhost:$PORT > "$OUT/d1000.txt"
echo "uptime: $(uptime)"
vegeta attack -targets="$OUT/d100.txt" -rate=300 -duration=5s > /dev/null    # warm-up
vegeta attack -targets="$OUT/d1000.txt" -rate=100 -duration=5s > /dev/null
SPECS=${SPECS:-"d100:2000 d100:6000 d100:10000 d100:14000 d100:20000 d1000:500 d1000:1000 d1000:1500 d1000:3000 d100:2000"}
for spec in $SPECS; do
  spec=${spec/:/ }
  set -- $spec
  vegeta attack -targets="$OUT/$1.txt" -rate=$2 -duration=${SECS}s -timeout=5s > "$OUT/$1-$2.bin"; trap "rm -f $OUT/*.bin" EXIT
  printf "%-6s %6s/s  " $1 $2
  vegeta report -type=json "$OUT/$1-$2.bin" | python3 -c "
import json,sys; r=json.load(sys.stdin); l=r['latencies']; c=r['status_codes']
print('200: %5.1f%%  503: %5.1f%%  other: %4.1f%%  ok/s %6.0f  p50 %6.2f ms  p99 %7.2f ms  KB/resp %5.1f' % (100*c.get('200',0)/r['requests'], 100*c.get('503',0)/r['requests'], 100*(r['requests']-c.get('200',0)-c.get('503',0))/r['requests'], r['throughput'], l['50th']/1e6, l['99th']/1e6, r['bytes_in']['mean']/1024))"
done
echo "uptime: $(uptime)"
