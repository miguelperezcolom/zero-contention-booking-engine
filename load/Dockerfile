# zcbe-load: static binary on distroless (no shell, non-root). Build from load/:
#   docker build -t zcbe-load .
#   docker run --rm --network host zcbe-load run --target http://localhost:8080 --rates 500,1000 --step 10s
FROM golang:1.23-alpine AS build
WORKDIR /src
COPY go.mod ./
RUN go mod download
COPY . .
RUN CGO_ENABLED=0 go test ./internal/hist ./internal/mix \
 && CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/zcbe-load .

FROM gcr.io/distroless/static-debian12:nonroot
COPY --from=build /out/zcbe-load /zcbe-load
EXPOSE 8090
ENTRYPOINT ["/zcbe-load"]
