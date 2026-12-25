#!/bin/sh
# For build machines: unpacks the Blood toolchain bloodle is written for into DIR and prints the folder to put on PATH.
# Usage: ci/blood.sh DIR
set -eu
version=0.0.23
pack=tar.gz
case $(uname -sm) in
  "Linux x86_64") name=linux-x86_64 sum=22bc7b4896607dfc0d69dab91db54416b94367b81646e77d12054f682866ec9a ;;
  "Linux aarch64") name=linux-arm64 sum=d91624e00ac7560d213b17b6e0e44bd147710971a15a4fbd6985bf6efb506d7e ;;
  "Darwin arm64") name=macos-arm64 sum=f211878a859e2c230a952092a10b07979783afc18d68ab321f4ea927c3e34355 ;;
  MINGW*" x86_64"|MSYS*" x86_64") name=windows-x86_64 pack=zip sum=5db3eb5c56217271f373b0000e5e6f8943a2eb22bf043af9d9da8aa95a2869dc ;;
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
