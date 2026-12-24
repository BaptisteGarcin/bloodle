#!/bin/sh
# Clang for static Linux builds on Debian and Ubuntu: for a musl target it does not look where they keep libgcc.
exec clang --gcc-install-dir="$(dirname "$(gcc -print-libgcc-file-name)")" "$@"
