#!/usr/bin/env bash
#
# Builds the Docker image of cohiradia-server, including all tests. Needs Docker (or Podman), no JDK.
# Tags: <name>:latest and <name>:<git commit>, with "-dirty" for uncommitted changes.
#
# Usage: scripts/docker-build.sh
#   IMAGE=name             image name (default cohiradia-server)
#   PLATFORM=linux/amd64   target platform (default: the one of this machine)
#   SKIP_TESTS=1           build without tests
set -euo pipefail

cd "$(dirname "$0")/.."
IMAGE="${IMAGE:-cohiradia-server}"
VERSION="$(git rev-parse --short HEAD)$([ -z "$(git status --porcelain)" ] || echo -dirty)"

ENGINE="$(command -v docker || command -v podman)" || { echo "Docker or Podman is required." >&2; exit 1; }

"$ENGINE" build \
    ${PLATFORM:+--platform "$PLATFORM"} \
    ${SKIP_TESTS:+--build-arg MAVEN_ARGS=-DskipTests} \
    --label "org.opencontainers.image.revision=$VERSION" \
    -t "$IMAGE:latest" -t "$IMAGE:$VERSION" .

echo "Built $IMAGE:latest and $IMAGE:$VERSION"
