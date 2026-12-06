# Rust search node (src/bin/node.rs) fed by Kafka: the same HTTP contract as search-node.
# Build context = ports/rust:
#
#   docker buildx build --platform linux/amd64,linux/arm64 -t miguelperezcolom/zcbe-search-node-rust:<tag> --push ports/rust
#
# Multi-arch: each platform compiles natively in its own builder stage (under QEMU on a single-arch
# machine: slow, ~10+ min with fat LTO, but no cross linker to set up). The only C in the build is
# lz4 (rskafka's lz4 compression, built by the `cc` crate with the image's gcc): no librdkafka, no
# cmake, no OpenSSL. No `-C target-cpu=native`: the image must run on any CPU of its architecture.
FROM rust:1-bookworm AS build
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY wasm/Cargo.toml wasm/Cargo.toml
COPY wasm/src wasm/src
COPY src src
COPY tests tests
RUN --mount=type=cache,target=/usr/local/cargo/registry \
    --mount=type=cache,target=/src/target \
    cargo build --release --locked --bin node && cp target/release/node /node

# glibc + libgcc, nothing else (no shell); runs as an unprivileged user
FROM gcr.io/distroless/cc-debian12:nonroot
COPY --from=build /node /usr/local/bin/zcbe-node
EXPOSE 8080
# Every option is also an environment variable: ZCBE_KAFKA, ZCBE_THREADS, ZCBE_QUEUE, ZCBE_MAX_LIMIT,
# ZCBE_RATE_LIMIT, ZCBE_MAX_REPEAT, ZCBE_DESTINATIONS, ZCBE_KAFKA_WAIT (see README). Probes: GET /health.
ENV ZCBE_PORT=8080
ENTRYPOINT ["/usr/local/bin/zcbe-node"]
