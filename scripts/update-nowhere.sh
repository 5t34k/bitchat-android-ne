#!/bin/bash
# Updates the bundled Nowhere renderer from a local build.
# Usage: ./scripts/update-nowhere.sh [path-to-nowhr-build]
# Default path: ~/Documents/instantstore/nowhere-public/nowhr/build

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
ASSETS_DIR="$PROJECT_DIR/app/src/main/assets/nowhere"
BUILD_DIR="${1:-$HOME/Documents/instantstore/nowhere-public/nowhr/build}"

if [ ! -d "$BUILD_DIR" ]; then
    echo "Error: Build directory not found: $BUILD_DIR"
    echo "Usage: $0 [path-to-nowhr-build]"
    exit 1
fi

echo "Source:  $BUILD_DIR"
echo "Target:  $ASSETS_DIR"

# Clean and copy
rm -rf "$ASSETS_DIR"
mkdir -p "$ASSETS_DIR"
cp -r "$BUILD_DIR"/* "$ASSETS_DIR"/

# Rename _app to nw-app (Android AAPT strips directories starting with _)
if [ -d "$ASSETS_DIR/_app" ]; then
    mv "$ASSETS_DIR/_app" "$ASSETS_DIR/nw-app"
    echo "Renamed _app -> nw-app"
fi

# Replace all _app/ references in HTML and JS files
find "$ASSETS_DIR" -type f \( -name "*.html" -o -name "*.js" \) \
    -exec sed -i 's|_app/|nw-app/|g' {} \;
echo "Replaced _app/ references"

# Strip the service worker registration from s.html and recompute CSP hash.
# WebViewAssetLoader serves all assets locally, so the SW adds no value — but
# its cache-first strategy would pin a previous build's JS in WebView storage
# across reinstalls and prevent v2 decoder updates from ever taking effect.
if command -v python3 &>/dev/null; then
    NEW_HASH=$(python3 -c "
import hashlib, base64, re
path = '$ASSETS_DIR/s.html'
with open(path, 'r') as f:
    html = f.read()
html = re.sub(
    r\"\n\s*if \('serviceWorker' in navigator\) \{[^}]*?\}\);\s*\}\",
    '',
    html,
    flags=re.DOTALL,
)
with open(path, 'w') as f:
    f.write(html)
match = re.search(r'<script>(.*?)</script>', html, re.DOTALL)
if match:
    h = hashlib.sha256(match.group(1).encode('utf-8')).digest()
    print(base64.b64encode(h).decode('utf-8'))
")
    if [ -n "$NEW_HASH" ]; then
        sed -i "s|'sha256-[A-Za-z0-9+/=]*'|'sha256-$NEW_HASH'|" "$ASSETS_DIR/s.html"
        echo "Stripped SW registration, updated CSP hash: sha256-$NEW_HASH"
    fi
fi

# Verify
FILE_COUNT=$(find "$ASSETS_DIR" -type f | wc -l)
echo "Done. $FILE_COUNT files bundled."
