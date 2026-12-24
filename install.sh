#!/bin/sh
# Copies bloodle to ~/.local/share/bloodle and links ~/.local/bin/bloodle to it.
# Works from the sources, after ./build.sh, and from an unpacked release.
set -eu
cd "$(dirname "$0")"
from=dist
[ ! -x bin/bloodle ] || from=.
[ -x $from/bin/bloodle ] || { echo "run ./build.sh first" >&2; exit 1; }
to=$HOME/.local/share/bloodle
mkdir -p "$to/bin" "$to/lib" "$HOME/.local/bin"
cp $from/lib/* "$to/lib/"
cp $from/bin/bloodle "$to/bin/bloodle.new" && mv "$to/bin/bloodle.new" "$to/bin/bloodle"
ln -sf "$to/bin/bloodle" "$HOME/.local/bin/bloodle"
echo "installed: $HOME/.local/bin/bloodle"
case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) echo "add $HOME/.local/bin to your PATH" ;; esac
command -v curl >/dev/null || echo "bloodle needs curl to download dependencies"
