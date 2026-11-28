#!/usr/bin/env bash
# Constant-rate HTTP load against the C search node (same method as docs/results/http/run-preliminary.sh).
#   ports/c/http/run-vegeta.sh [work dir]
# The server must be running: (cd ports/c && make server && ./build/server ../golden --port $PORT).
# Targets: if $JAVA_TARGETS holds the d100.txt / d1000.txt of the Java run (destinations 2 and 4 of the
# 5-destination spec) they are remapped to the golden catalog (destinations 1 and 2); otherwise they
# are generated from ports/golden/requests.csv (300 varied requests per destination).
set -euo pipefail
PORT=${PORT:-28931}
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=${1:-$(mktemp -d)}
mkdir -p "$WORK" && cd "$WORK"
if [ -n "${JAVA_TARGETS:-}" ] && [ -f "$JAVA_TARGETS/d100.txt" ]; then
  sed -e "s/localhost:[0-9]*/localhost:$PORT/" -e 's/destination=2&/destination=1\&/' "$JAVA_TARGETS/d100.txt" > d100.txt
  sed -e "s/localhost:[0-9]*/localhost:$PORT/" -e 's/destination=4&/destination=2\&/' "$JAVA_TARGETS/d1000.txt" > d1000.txt
else
  python3 - "$HERE/../../golden/requests.csv" "$PORT" <<'PY'
import csv, datetime, sys
day = lambda d: (datetime.date(1970, 1, 1) + datetime.timedelta(days=int(d))).isoformat()
out = {"1": open("d100.txt", "w"), "2": open("d1000.txt", "w")}
for r in csv.DictReader(open(sys.argv[1])):
    if r["destination"] in out:
        occ = "-".join([r["adults"]] + [a for a in r["childAges"].split(";") if a])
        out[r["destination"]].write("GET http://localhost:%s/v2/hotel/available?destination=%s&checkin=%s&checkout=%s"
            "&occupancy=%s&rooms=%s&channel=%s&market=%s&bookingDate=%s\n\n" % (sys.argv[2], r["destination"],
            day(r["checkIn"]), day(int(r["checkIn"]) + int(r["nights"])), occ, r["rooms"], r["channel"], r["market"],
            day(r["bookingDay"])))
PY
fi
echo "uptime: $(uptime)"
vegeta attack -targets=d100.txt -rate=300 -duration=15s > /dev/null      # warm-up
vegeta attack -targets=d1000.txt -rate=100 -duration=10s > /dev/null
RATES=${RATES:-"d100:2000 d100:4000 d100:8000 d100:12000 d100:16000 d1000:500 d1000:1000 d1000:1500 d1000:3000 d100:2000"}
for spec in $RATES; do
  t=${spec%%:*}; rate=${spec##*:}
  printf "%-6s %5s/s  " $t $rate
  # streamed into the report: saved results hold every body (GBs at these rates)
  vegeta attack -targets=$t.txt -rate=$rate -duration=20s -timeout=5s | vegeta report -type=json | python3 -c "
import json,sys; r=json.load(sys.stdin); l=r['latencies']; c=r['status_codes']
print('200: %5.1f%%  503: %5.1f%%  other: %4.1f%%  ok/s %6.0f  p50 %6.2f ms  p99 %7.2f ms  KB/resp %5.1f' % (100*c.get('200',0)/r['requests'], 100*c.get('503',0)/r['requests'], 100*(r['requests']-c.get('200',0)-c.get('503',0))/r['requests'], r['throughput'], l['50th']/1e6, l['99th']/1e6, r['bytes_in']['mean']/1024))"
done
echo "uptime: $(uptime)"
