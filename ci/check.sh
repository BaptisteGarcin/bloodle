#!/bin/sh
# Runs one of the scripts in checks/ and fails when a line says DIFF, when it stops early or when it checks nothing.
# Usage: ci/check.sh NAME WORKDIR [argument...]
set -eu
name=$1; dir=$2; shift 2
log=$(mktemp)
code=0
# There, python3 may only offer to install itself.
case $(uname -s) in MINGW*|MSYS*) python=python ;; *) python=python3 ;; esac
"$python" "$(dirname "$0")/../checks/$name.py" "$dir" "$@" >"$log" 2>&1 || code=$?
cat "$log"
if [ "$code" != 0 ] || grep -q '^DIFF' "$log" || ! grep -q '^OK' "$log"; then
  rm "$log"; echo "$name failed (exit $code)" >&2; exit 1
fi
rm "$log"
