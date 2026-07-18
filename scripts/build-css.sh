#!/usr/bin/env bash
#
# Compiles the Tailwind source (cohiradia-server/src/main/tailwind/app.css) into the committed
# stylesheet cohiradia-server/src/main/resources/META-INF/resources/view2/css/app.css.
# The stylesheet lives under /view2/ because the production reverse proxy (Plesk/nginx) only
# forwards the known path prefixes (/view2, /api, /files, ...) to the Quarkus app.
#
# Uses the Tailwind v4 standalone CLI (no Node/npm needed); the binary is downloaded once into
# scripts/.tailwind/ (git-ignored). Re-run this script whenever utility classes in the Qute
# templates or the Tailwind source change, and commit the regenerated app.css.
#
# Usage: scripts/build-css.sh [--watch]
set -euo pipefail

VERSION="${TAILWIND_VERSION:-v4.1.14}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CACHE_DIR="$ROOT/scripts/.tailwind"

case "$(uname -s)-$(uname -m)" in
    Darwin-arm64)  TARGET="macos-arm64" ;;
    Darwin-x86_64) TARGET="macos-x64" ;;
    Linux-x86_64)  TARGET="linux-x64" ;;
    Linux-aarch64) TARGET="linux-arm64" ;;
    *) echo "Unsupported platform: $(uname -s)-$(uname -m)" >&2; exit 1 ;;
esac

BIN="$CACHE_DIR/tailwindcss-$VERSION-$TARGET"
if [ ! -x "$BIN" ]; then
    echo "Downloading Tailwind CLI $VERSION ($TARGET) ..."
    mkdir -p "$CACHE_DIR"
    curl -fL --retry 3 -o "$BIN.tmp" \
        "https://github.com/tailwindlabs/tailwindcss/releases/download/$VERSION/tailwindcss-$TARGET"
    chmod +x "$BIN.tmp"
    mv "$BIN.tmp" "$BIN"
fi

"$BIN" \
    -i "$ROOT/cohiradia-server/src/main/tailwind/app.css" \
    -o "$ROOT/cohiradia-server/src/main/resources/META-INF/resources/view2/css/app.css" \
    --minify "$@"
