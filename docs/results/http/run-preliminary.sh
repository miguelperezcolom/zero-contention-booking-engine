#!/usr/bin/env bash
cd /private/tmp/claude-501/http
vegeta attack -targets=d100.txt -rate=300 -duration=15s > /dev/null
vegeta attack -targets=d1000.txt -rate=100 -duration=10s > /dev/null
for spec in "d100 2000" "d100 4000" "d100 6000" "d100 8000" "d100 12000" "d1000 500" "d1000 1000" "d1000 1500" "d1000 3000" "d100 2000"; do
  set -- $spec
  vegeta attack -targets=$1.txt -rate=$2 -duration=20s -timeout=5s > r3-$1-$2.bin
  printf "%-6s %5s/s  " $1 $2
  vegeta report -type=json r3-$1-$2.bin | python3 -c "
import json,sys; r=json.load(sys.stdin); l=r['latencies']; c=r['status_codes']
print('200: %5.1f%%  503: %5.1f%%  other: %4.1f%%  ok/s %6.0f  p50 %6.2f ms  p99 %7.2f ms  KB/resp %5.1f' % (100*c.get('200',0)/r['requests'], 100*c.get('503',0)/r['requests'], 100*(r['requests']-c.get('200',0)-c.get('503',0))/r['requests'], r['throughput'], l['50th']/1e6, l['99th']/1e6, r['bytes_in']['mean']/1024))"
done
