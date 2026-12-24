#!/bin/sh
# For build machines: unpacks the Blood toolchain bloodle is written for into DIR and prints the folder to put on PATH.
# Usage: ci/blood.sh DIR
set -eu
version=0.0.22
pack=tar.gz
case $(uname -sm) in
  "Linux x86_64") name=linux-x86_64 sum=f2189452575967f00d754e8a9c67dc6a915f9d8e8110b65514dcf52547e20b7b ;;
  "Linux aarch64") name=linux-arm64 sum=2a40114ff137097ea3910351f8859762712af567d5d4387ccf92ed15071da468 ;;
  "Darwin arm64") name=macos-arm64 sum=c25990eff1787df0a1be04a66173f5f46c32d0c9c90766ec3b28a70d6f17d5c4 ;;
  MINGW*" x86_64"|MSYS*" x86_64") name=windows-x86_64 pack=zip sum=52292dd17861f8f33edab7b8f395e52487d184c5da01c6e2392d2cb2132cfbff ;;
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
