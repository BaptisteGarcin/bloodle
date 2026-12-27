#!/bin/sh
# Builds bloodle into dist/: the Blood engine and the JVM worker. Needs Blood 0.0.24 and a JDK 17+ in JAVA_HOME.
# BLOOD_TARGET=x86_64-unknown-linux-musl makes a static Linux binary (needs musl-dev, and BLOOD_CC=$PWD/ci/clang-musl.sh on Debian or Ubuntu); BLOOD_CPU=generic, one for older CPUs.
# On Windows, run it in Git Bash. Blood wants Clang 16+, lld-link and the C++ tools of Visual Studio there.
set -eu
cd "$(dirname "$0")"
command -v blood >/dev/null || PATH="$HOME/.blood/bin:$PATH"
case $(uname -s) in MINGW*|MSYS*) exe=.exe ;; *) exe= ;; esac
mkdir -p dist/bin dist/lib
(cd worker && ./build.sh >/dev/null)
cp worker/dist/*.jar gradle-side/*.gradle dist/lib/
(cd engine && blood build --release --lto thin ${BLOOD_TARGET:+--target "$BLOOD_TARGET"} -o "../dist/bin/bloodle$exe")
