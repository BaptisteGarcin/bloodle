# bloodle

A build tool that takes Gradle's command line and build files. The engine is written in
[Blood](https://github.com/anomalyco/blood); a small JVM worker stays warm to run javac, the Kotlin compiler and tests.

    ./build.sh      # needs Blood 0.0.22 and JAVA_HOME on a JDK 17+
    ./install.sh    # links ~/.local/bin/bloodle
    bloodle build

## What runs natively, and what goes to Gradle

bloodle reads the whole build before running anything. If it meets something it does not fully understand, it says so on
stderr and runs the project's `gradlew` (or `gradle`) with the same arguments. `--no-fallback` turns that into an error.
**So Gradle must stay available for any project that is not covered below.**

Native:

- `build.gradle` and `build.gradle.kts` made of plain declarations; multi-project builds; `allprojects`/`subprojects`
- plugins `java`, `java-library`, `application`, `base`, Kotlin JVM 2.x
- Maven repositories over HTTPS: POMs, BOMs, exclusions, Gradle module metadata, SHA-1 checks
- `clean`, `classes`, `compile*`, `process*Resources`, `test`, `jar`, `assemble`, `check`, `build`, `run`, `startScripts`,
  `distZip`, `distTar`, `installDist`
- JUnit Platform tests, `--tests`, `-x`, `-p`, `-q`, `--offline`, `--rerun-tasks`, `--continue`, `--args`
- annotation processors, toolchains among the JDKs already installed

Goes to Gradle: every other plugin (Spring Boot, Android, Shadow, KSP, in-house ones), `buildSrc`, version catalogs,
variables, conditions and custom tasks in scripts, `-P`, init scripts, lock files, dependency verification, snapshots and
version ranges, repositories with credentials, JUnit 4 without the Platform, Java above 21.

## Known differences

- Start scripts are shorter than Gradle's. No HTML test report is written, only the XML files.
- After a failed test, modules already running finish. Gradle would skip some of them.
- Classpaths hold the same jars as Gradle's, but in rare version conflicts not in the same order.
- `--stop` stops bloodle's workers, not Gradle's daemons.
- Only macOS has been tested. Blood itself is a pre-alpha language.

## Extra options

`--no-fallback` · `--classpaths` prints each module's resolved jars.

State lives in `<module>/build/bloodle` and in `~/.bloodle` (`BLOODLE_HOME`). The worker exits after 30 idle minutes.
