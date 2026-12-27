#!/bin/sh
# For build machines: unpacks the Blood toolchain bloodle is written for into DIR and prints the folder to put on PATH.
# Usage: ci/blood.sh DIR
set -eu
version=0.0.24
pack=tar.gz
case $(uname -sm) in
  "Linux x86_64") name=linux-x86_64 sum=e17a873659d8efbc8b772a50fdfda5d4caa34918f03d69b7bbc519028aceda94 ;;
  "Linux aarch64") name=linux-arm64 sum=668b100fa33ad18a6ecd06977bf758c0c24eccdcdf2ea8f813d37d83c7f483d9 ;;
  "Darwin arm64") name=macos-arm64 sum=092cfc0b1a1b47b59e237d0ccf419a0c39ccc57e2f88b348fea947490574fac7 ;;
  MINGW*" x86_64"|MSYS*" x86_64") name=windows-x86_64 pack=zip sum=4ccd1918b849cb54553112a2b00e8241a4e9b2b5f195dd6adef20937a86e1ab2 ;;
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
