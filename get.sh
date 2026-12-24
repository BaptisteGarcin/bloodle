#!/bin/sh
# Installs a published bloodle: no Blood and no C compiler needed, only curl, tar and a JDK.
# Usage: sh get.sh [version], the latest one by default.
set -eu
case $(uname -sm) in
  "Linux x86_64") name=bloodle-linux-x86_64 ;;
  "Linux aarch64") name=bloodle-linux-arm64 ;;
  "Darwin arm64") name=bloodle-macos-arm64 ;;
  *) echo "no published bloodle for $(uname -sm)" >&2; exit 1 ;;
esac
base=${BLOODLE_RELEASES:-https://github.com/BaptisteGarcin/bloodle/releases}
if [ $# -gt 0 ]; then base=$base/download/v${1#v}; else base=$base/latest/download; fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
for f in "$name.tar.gz" SHA256SUMS; do curl -fsSL --retry 3 -o "$tmp/$f" "$base/$f"; done
want=$(awk -v f="$name.tar.gz" '$2 == f { print $1 }' "$tmp/SHA256SUMS")
if command -v sha256sum >/dev/null; then got=$(sha256sum "$tmp/$name.tar.gz"); else got=$(shasum -a 256 "$tmp/$name.tar.gz"); fi
[ -n "$want" ] && [ "${got%% *}" = "$want" ] || { echo "checksum mismatch: $name.tar.gz" >&2; exit 1; }
tar -xzf "$tmp/$name.tar.gz" -C "$tmp"
sh "$tmp/$name/install.sh"
