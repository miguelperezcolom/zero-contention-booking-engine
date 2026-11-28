#!/usr/bin/env bash
# Builds the browser package into wasm/pkg: zcbe.wasm + zcbe.js (+ zcbe.d.ts) and the data bundle
# of destination 1 (100 hotels) from the golden data. Needs the wasm32-unknown-unknown target:
#   rustup target add wasm32-unknown-unknown   (Homebrew's rust has no wasm std: use rustup's)
set -euo pipefail
cd "$(dirname "$0")/.."
# Homebrew's rust has no wasm32 std: use rustup's toolchain explicitly (its proxies may resolve
# to Homebrew's binaries first on PATH)
TC="${RUSTUP_HOME:-$HOME/.rustup}/toolchains/stable-$(uname -m | sed 's/arm64/aarch64/')-apple-darwin/bin"
[ -d "$TC" ] || TC="$(dirname "$(rustup which rustc 2>/dev/null || echo /usr/bin/rustc)")"
CARGO="env RUSTC=$TC/rustc $TC/cargo"
$CARGO build -p zcbe-wasm --target wasm32-unknown-unknown --profile wasm
mkdir -p wasm/pkg
cp target/wasm32-unknown-unknown/wasm/zcbe_wasm.wasm wasm/pkg/zcbe.wasm
if command -v wasm-opt >/dev/null 2>&1; then wasm-opt -O3 wasm/pkg/zcbe.wasm -o wasm/pkg/zcbe.wasm; fi
cp wasm/zcbe.js wasm/zcbe.d.ts wasm/pkg/
cargo run -q --release --bin bundle -- 1 wasm/pkg/destination-1.zcbb
gzip -9 -k -f wasm/pkg/destination-1.zcbb
ls -l wasm/pkg
