#!/bin/sh
# For build machines: unpacks the Blood toolchain bloodle is written for into DIR and prints the folder to put on PATH.
# Usage: ci/blood.sh DIR
set -eu
version=0.0.30
pack=tar.gz
case $(uname -sm) in
  "Linux x86_64") name=linux-x86_64 sum=634709a5df3dcea0b6922ad6d48c426cfe92987f1457c4a13e678ab4915cf1ab ;;
  "Linux aarch64") name=linux-arm64 sum=db755c912a1de54152ba1cb7bebcc0cf7266356416df4f29e650df3bae96a387 ;;
  "Darwin arm64") name=macos-arm64 sum=302e8fa1c7cdf15822870f8c4577eb7fd1f4796f06beedba6f545f2ac55007ed ;;
  MINGW*" x86_64"|MSYS*" x86_64") name=windows-x86_64 pack=zip sum=cd2afe5aeeb4a63d72cf7800b27bb349a99b069ddbae7592852778dbf9fddbec ;;
  *) echo "no Blood toolchain for $(uname -sm)" >&2; exit 1 ;;
esac
mkdir -p "$1"
file=$1/blood.$pack
curl -fsSL --proto '=https' --proto-redir '=https' --retry 3 -o "$file" "https://github.com/anomalyco/blood/releases/download/v$version/blood-$version-$name.$pack"
# Read from stdin: a name with a backslash in it would change what is printed.
if command -v sha256sum >/dev/null; then got=$(sha256sum <"$file"); else got=$(shasum -a 256 <"$file"); fi
[ "${got%% *}" = "$sum" ] || { echo "checksum mismatch: Blood $version for $name" >&2; exit 1; }
# Git Bash may have no unzip, and its own tar cannot read a zip. The one Windows comes with can.
if [ $pack = zip ]; then "$(cygpath -u "$SYSTEMROOT")/System32/tar.exe" -xf "$(cygpath -w "$file")" -C "$(cygpath -w "$1")"; else tar -xzf "$file" -C "$1"; fi
rm "$file"
tool=$(find "$1" \( -name blood -o -name blood.exe \) -type f | head -1)
[ -n "$tool" ] || { echo "no blood program in the archive" >&2; exit 1; }
cd "$(dirname "$tool")"
# Other programs than Git Bash read this too.
if [ $pack = zip ]; then pwd -W; else pwd; fi
