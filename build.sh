#!/bin/sh
# Builds bloodle into dist/: the Blood engine and the JVM worker. Needs Blood 0.0.22 and a JDK 17+ in JAVA_HOME.
set -eu
cd "$(dirname "$0")"
command -v blood >/dev/null || PATH="$HOME/.blood/bin:$PATH"
mkdir -p dist/bin dist/lib
(cd worker && ./build.sh >/dev/null)
cp worker/dist/*.jar gradle-side/export.gradle dist/lib/
(cd engine && blood build --release -o ../dist/bin/bloodle)
