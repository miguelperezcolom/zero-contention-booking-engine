# zcbe-load: static binary on distroless (no shell, non-root). Build from load/:
#   docker build -t zcbe-load .
#   docker run --rm --network host zcbe-load run --target http://localhost:8080 --rates 500,1000 --step 10s
# The build stage runs natively and cross-compiles (GOOS/GOARCH): no emulation, which crashes the Go
# toolchain under QEMU on an arm64 host.
FROM --platform=$BUILDPLATFORM golang:1.23-alpine AS build
ARG TARGETOS TARGETARCH
WORKDIR /src
COPY go.mod ./
RUN go mod download
COPY . .
RUN CGO_ENABLED=0 go test ./internal/hist ./internal/mix \
 && CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath -ldflags="-s -w" -o /out/zcbe-load .

FROM gcr.io/distroless/static-debian12:nonroot
COPY --from=build /out/zcbe-load /zcbe-load
EXPOSE 8090
ENTRYPOINT ["/zcbe-load"]
