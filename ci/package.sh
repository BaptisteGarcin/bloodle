#!/bin/sh
# Packs dist/ as an archive that installs itself. Usage: ci/package.sh linux-x86_64 OUTDIR
set -eu
cd "$(dirname "$0")/.."
name=bloodle-$1
tmp=$(mktemp -d)
mkdir -p "$tmp/$name/bin" "$tmp/$name/lib" "$2"
cp dist/bin/bloodle "$tmp/$name/bin/"
cp dist/lib/* "$tmp/$name/lib/"
cp install.sh README.md "$tmp/$name/"
tar -czf "$2/$name.tar.gz" -C "$tmp" "$name"
rm -rf "$tmp"
