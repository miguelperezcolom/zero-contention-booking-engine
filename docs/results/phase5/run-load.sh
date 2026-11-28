#!/usr/bin/env bash
# Phase 5 measurements over HTTP against a running backoffice (write side) and a Kafka-fed search node.
#   BO=http://localhost:8091 NODE=http://localhost:8181 docs/results/phase5/run-load.sh [prebook|book|visibility|search|all]
# See docs/results/JOURNAL.md (2026-11-28, phase 5) for the set-up used.
set -euo pipefail
cd "$(dirname "$0")/../../.."
BO=${BO:-http://localhost:8091}
NODE=${NODE:-http://localhost:8181}
L() { java docs/results/phase5/BookingLoad.java backoffice="$BO" node="$NODE" "$@" 2>&1 | grep -v WARNING; }
what=${1:-all}
uptime
if [[ $what == prebook || $what == all ]]; then
  L mode=prebook threads=1 seconds=15; uptime
  L mode=prebook threads=50 seconds=20; uptime
  L mode=prebook threads=50 seconds=20 release=false; uptime
fi
if [[ $what == search || $what == all ]]; then
  L mode=search threads=50 seconds=15; uptime
fi
if [[ $what == book || $what == all ]]; then
  L mode=book threads=1 count=20; uptime
  L mode=book threads=20 count=200; uptime
fi
if [[ $what == visibility || $what == all ]]; then
  L mode=visibility rounds=60; uptime
fi
