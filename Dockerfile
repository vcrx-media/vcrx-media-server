# VCRX Media Server. Built from the repo root:
#   docker build -t vcrx-media-server .
# Runtime is Debian with vanilla FFmpeg from the Debian archive.
# Released for linux/amd64 and linux/arm64: the build stage runs on the
# builder's own architecture and cross-compiles, so Go is never emulated.

FROM --platform=$BUILDPLATFORM golang:1.26.12-trixie@sha256:a4e5273a163a48d467ecdf092c9c56e64c3c5d239912fd283b6185c7876da915 AS build
WORKDIR /src
COPY server/go.mod server/go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY server/ ./
ARG VERSION=dev
ARG TARGETOS TARGETARCH
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath -ldflags "-s -w -X main.version=${VERSION}" -o /out/vcrx ./cmd/vcrx

# intel-media-va-driver-non-free is Intel's VA-API driver for video conversion
# on its graphics (VCRX_TRANSCODE_DEVICE). Only amd64 has it. It is MIT licensed but in
# Debian's non-free section, because its shaders come as binaries without
# source. Chips before Gen 12 need those shaders to encode H.264 at a set
# bitrate; the driver in Debian main lacks them. Nothing else is from non-free.
FROM debian:trixie-slim@sha256:f6b08b09a05725f9431502d3b5714f5c4576e82c1a84fa1debe0c24a7e0c3ec4
ARG TARGETARCH
RUN driver= \
 && if [ "$TARGETARCH" = amd64 ]; then \
      driver=intel-media-va-driver-non-free \
      && sed -i 's/^Components: main$/Components: main non-free/' /etc/apt/sources.list.d/debian.sources; \
    fi \
 && apt-get update \
 && apt-get install -y --no-install-recommends ffmpeg ca-certificates tzdata $driver \
 && apt-get upgrade -y \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --gid 1000 vcrx && useradd --uid 1000 --gid 1000 --no-create-home --shell /usr/sbin/nologin vcrx \
 && mkdir -p /config /cache /media && chown vcrx:vcrx /config /cache
COPY --from=build /out/vcrx /usr/local/bin/vcrx
USER vcrx
ENV VCRX_CONFIG_DIR=/config VCRX_CACHE_DIR=/cache VCRX_MEDIA_ROOTS=/media VCRX_INSTALL=docker
EXPOSE 3750
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
  CMD ["vcrx", "healthcheck"]
ENTRYPOINT ["vcrx"]
CMD ["serve"]
