#!/bin/sh
# Copies dist/ to ~/.local/share/bloodle and links ~/.local/bin/bloodle to it.
set -eu
cd "$(dirname "$0")"
[ -x dist/bin/bloodle ] || { echo "run ./build.sh first" >&2; exit 1; }
to=$HOME/.local/share/bloodle
mkdir -p "$to/bin" "$to/lib" "$HOME/.local/bin"
cp dist/lib/*.jar "$to/lib/"
cp dist/bin/bloodle "$to/bin/bloodle.new" && mv "$to/bin/bloodle.new" "$to/bin/bloodle"
ln -sf "$to/bin/bloodle" "$HOME/.local/bin/bloodle"
echo "installed: $HOME/.local/bin/bloodle"
