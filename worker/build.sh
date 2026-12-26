#!/bin/sh
# Builds the JVM side into worker/dist: worker.jar, driver.jar, junit.jar.
set -eu
cd "$(dirname "$0")"
central=https://repo.maven.apache.org/maven2
mkdir -p lib
fetch() { # path sha1-verified
  f="lib/$(basename "$1")"
  [ -s "$f" ] && return 0
  curl -fsS --retry 6 --proto '=https' -o "$f.tmp" "$central/$1"
  want=$(curl -fsS --retry 6 --proto '=https' "$central/$1.sha1" | cut -c1-40)
  if command -v sha1sum >/dev/null; then got=$(sha1sum "$f.tmp"); else got=$(shasum -a 1 "$f.tmp"); fi
  got=${got%% *}
  [ "$want" = "$got" ] || { echo "checksum mismatch: $1" >&2; exit 1; }
  mv "$f.tmp" "$f"
}
fetch org/jetbrains/kotlin/kotlin-build-tools-api/2.2.20/kotlin-build-tools-api-2.2.20.jar
fetch org/jetbrains/kotlin/kotlin-stdlib/2.2.20/kotlin-stdlib-2.2.20.jar
fetch org/junit/platform/junit-platform-launcher/1.8.2/junit-platform-launcher-1.8.2.jar
fetch org/junit/platform/junit-platform-engine/1.8.2/junit-platform-engine-1.8.2.jar
fetch org/junit/platform/junit-platform-commons/1.8.2/junit-platform-commons-1.8.2.jar
fetch org/opentest4j/opentest4j/1.2.0/opentest4j-1.2.0.jar
fetch junit/junit/4.13.2/junit-4.13.2.jar
fetch org/testng/testng/7.5.1/testng-7.5.1.jar
fetch org/apiguardian/apiguardian-api/1.1.2/apiguardian-api-1.1.2.jar
rm -rf out dist
mkdir -p dist
# In Git Bash, for Windows.
case $(uname -s) in MINGW*|MSYS*) sep=';' ;; *) sep=: ;; esac
cp=$(ls lib/*.jar | tr '\n' "$sep")
# Tests bring their own Spring.
mkdir -p out/stubs
"${JAVA_HOME:?set JAVA_HOME to a JDK 17+}/bin/javac" --release 8 -d out/stubs $(find stubs -name '*.java')
cp="$cp$sep""out/stubs"
for part in src:worker:17 driver:driver:17 junit:junit:8; do
  dir=${part%%:*}; rest=${part#*:}; name=${rest%%:*}; release=${rest#*:}
  mkdir -p "out/$name"
  # The worker puts one report together from those of several test JVMs.
  extra=; [ "$name" != worker ] || extra=junit/bloodle/junit/Page.java
  "${JAVA_HOME:?set JAVA_HOME to a JDK 17+}/bin/javac" --release "$release" -Xlint:all,-options,-classfile,-serial -d "out/$name" -cp "$cp" $(find "$dir" -name '*.java') $extra
  [ ! -d "$dir/META-INF" ] || cp -R "$dir/META-INF" "out/$name/"
  manifest=
  if [ "$name" = junit ]; then printf 'Premain-Class: bloodle.junit.Hot\nCan-Redefine-Classes: true\n' > out/agent.mf; manifest=--manifest=out/agent.mf; fi
  "$JAVA_HOME/bin/jar" --create --file "dist/$name.jar" $manifest -C "out/$name" .
done
ls -l dist
