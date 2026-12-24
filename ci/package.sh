#!/bin/sh
# Packs dist/ as an archive that installs itself. Usage: ci/package.sh linux-x86_64 OUTDIR, or windows-x86_64 in Git Bash.
set -eu
cd "$(dirname "$0")/.."
name=bloodle-$1
tmp=$(mktemp -d)
mkdir -p "$tmp/$name/bin" "$tmp/$name/lib" "$2"
case $1 in windows-*) exe=.exe install=install.ps1 ;; *) exe= install=install.sh ;; esac
cp "dist/bin/bloodle$exe" "$tmp/$name/bin/"
cp dist/lib/* "$tmp/$name/lib/"
cp $install README.md "$tmp/$name/"
if [ -n "$exe" ]; then
  FROM=$(cygpath -w "$tmp/$name") TO=$(cygpath -w "$2/$name.zip") powershell -NoProfile -Command '$ErrorActionPreference = "Stop"; Compress-Archive -Force $env:FROM $env:TO'
else
  tar -czf "$2/$name.tar.gz" -C "$tmp" "$name"
fi
rm -rf "$tmp"
