#!/bin/sh
# Runs inside the loadgen pod (/work holds vegeta, targets.py, analyze.py and the targets files).
#   attack.sh LABEL TARGETS SIZES DURATION_S RATE [RATE ...]
# One vegeta attack per rate at a constant rate (open model), one JSON summary line per rate
# appended to results.jsonl. Raw results are deleted after the summary (disk).
set -e
label=$1; targets=$2; sizes=$3; duration=$4; shift 4
cd /work
for rate in "$@"; do
  ./vegeta attack -targets="$targets" -rate="$rate" -duration="${duration}s" -timeout=5s > run.bin
  ./vegeta encode --to json < run.bin | python3 analyze.py "$label@$rate" "$sizes" "$duration" | tee -a results.jsonl
  rm -f run.bin
done
