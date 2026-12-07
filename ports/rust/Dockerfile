# Rust search node (src/bin/node.rs) fed by Kafka: the same HTTP contract as search-node.
# Build context = ports/rust:
#
#   docker buildx build --platform linux/amd64,linux/arm64 -t miguelperezcolom/zcbe-search-node-rust:<tag> --push ports/rust
#
# Multi-arch: one native builder cross-compiles for each platform (gcc cross linker from Debian). The only C in the build is
# lz4 (rskafka's lz4 compression, built by the `cc` crate with the image's gcc): no librdkafka, no
# cmake, no OpenSSL. No `-C target-cpu=native`: the image must run on any CPU of its architecture.
# The build stage runs natively and cross-compiles to the target architecture: rustc and the Go
# toolchain crash under QEMU emulation of amd64 on an arm64 host (SIGSEGV in `rustc -vV`).
FROM --platform=$BUILDPLATFORM rust:1-bookworm AS build
ARG TARGETARCH
RUN case "$TARGETARCH" in \
      amd64) echo x86_64-unknown-linux-gnu > /rust-target; echo x86-64 > /gcc-arch ;; \
      arm64) echo aarch64-unknown-linux-gnu > /rust-target; echo aarch64 > /gcc-arch ;; \
      *) echo "unsupported $TARGETARCH" && exit 1 ;; \
    esac \
 && apt-get update && apt-get install -y --no-install-recommends gcc-$(cat /gcc-arch)-linux-gnu libc6-dev-$( [ "$TARGETARCH" = amd64 ] && echo amd64 || echo arm64 )-cross \
 && rm -rf /var/lib/apt/lists/* \
 && rustup target add $(cat /rust-target)
ENV CARGO_TARGET_X86_64_UNKNOWN_LINUX_GNU_LINKER=x86_64-linux-gnu-gcc \
    CC_x86_64_unknown_linux_gnu=x86_64-linux-gnu-gcc \
    CARGO_TARGET_AARCH64_UNKNOWN_LINUX_GNU_LINKER=aarch64-linux-gnu-gcc \
    CC_aarch64_unknown_linux_gnu=aarch64-linux-gnu-gcc
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY wasm/Cargo.toml wasm/Cargo.toml
COPY wasm/src wasm/src
COPY src src
COPY tests tests
RUN --mount=type=cache,target=/usr/local/cargo/registry \
    --mount=type=cache,target=/src/target,id=zcbe-rust-target-$TARGETARCH \
    T=$(cat /rust-target) && cargo build --release --locked --bin node --target $T \
 && cp target/$T/release/node /node

# glibc + libgcc, nothing else (no shell); runs as an unprivileged user
FROM gcr.io/distroless/cc-debian12:nonroot
COPY --from=build /node /usr/local/bin/zcbe-node
EXPOSE 8080
# Every option is also an environment variable: ZCBE_KAFKA, ZCBE_THREADS, ZCBE_QUEUE, ZCBE_MAX_LIMIT,
# ZCBE_RATE_LIMIT, ZCBE_MAX_REPEAT, ZCBE_DESTINATIONS, ZCBE_KAFKA_WAIT (see README). Probes: GET /health.
ENV ZCBE_PORT=8080
ENTRYPOINT ["/usr/local/bin/zcbe-node"]
