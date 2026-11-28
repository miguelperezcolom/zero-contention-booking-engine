#!/usr/bin/env bash
# Single reproducible benchmark command of the Rust port (see README.md).
# Needs the golden data (ports/README.md). Extra arguments go to the harness, e.g. --nights 3,7,14.
set -euo pipefail
cd "$(dirname "$0")"
export RUSTFLAGS="${RUSTFLAGS:--C target-cpu=native}"
export ZCBE_BUILD_RUSTFLAGS="$RUSTFLAGS"
cargo build --release --bin bench >/dev/null
rustc --version
sysctl -n machdep.cpu.brand_string 2>/dev/null || grep -m1 'model name' /proc/cpuinfo || true
exec ./target/release/bench "$@"
