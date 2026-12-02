#!/usr/bin/env bash
# builds the chrome extension (the clip screen, compiled to wasm) for the chrome web store.
# the popup talks to whichever single host the manifest grants access to; the manifest in
# extension/src/wasmJsMain/resources grants the local stack, and this build swaps in
# production (or MOGUL_SERVER, if set).
#
#   bin/extension.sh [output-directory]    (default: extension/build/store)
#
# writes, in the output directory:
#   mogul-clip-<version>.zip    the file to upload to the store
#   mogul-clip-<version>/       the same thing unzipped, to "load unpacked" and try first
#
# to work on it against the local stack, load extension/build/dist/wasmJs/productionExecutable
# unpacked after ./gradlew :extension:wasmJsBrowserDistribution, and reload it after each build
set -euo pipefail

server="${MOGUL_SERVER:-https://studio.mogul.tools}"
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$(mkdir -p "${1:-$root/extension/build/store}" && cd "${1:-$root/extension/build/store}" && pwd)"

(cd "$root" && ./gradlew -q :extension:wasmJsBrowserDistribution)
dist="$root/extension/build/dist/wasmJs/productionExecutable"
version="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$dist/manifest.json")"
build="$out/mogul-clip-$version"
zip="$build.zip"

rm -rf "$build" "$zip"
cp -R "$dist" "$build"
rm -f "$build"/*.map "$build"/*.LICENSE.txt.map

python3 - "$build/manifest.json" "$server" <<'PY'
import json, sys
manifest = json.load(open(sys.argv[1]))
manifest["host_permissions"] = [sys.argv[2].rstrip("/") + "/*"]
json.dump(manifest, open(sys.argv[1], "w"), indent=2)
PY

(cd "$build" && zip -qrX "$zip" .)
echo "$zip"
echo "$build"
