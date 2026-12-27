#!/bin/sh
# Clang for static Linux builds on Debian and Ubuntu: for a musl target it does not look where they keep libgcc.
# Blood takes LTO only from a compiler whose name starts with clang.
exec clang --gcc-install-dir="$(dirname "$(gcc -print-libgcc-file-name)")" "$@"
