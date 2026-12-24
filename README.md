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

- `build.gradle` and `build.gradle.kts`: declarations, text variables, `ext`/`extra`, templates, `if`/`else`, `?:`,
  ternaries, `findProperty`/`hasProperty`, `System.getenv`; multi-project builds; `allprojects`/`subprojects`
- `gradle.properties`, `-Pname=value`, `ORG_GRADLE_PROJECT_*`; version catalogs (`gradle/libs.versions.toml`)
- plugins `java`, `java-library`, `application`, `base`, Kotlin JVM 2.x with its `spring`, `jpa`, `allopen`, `noarg` and
  `serialization` plugins
- Spring Boot 3 and 4 (`bootJar`, `bootRun`) and `io.spring.dependency-management`, including extra BOMs
- Maven repositories over HTTPS: POMs, BOMs, exclusions, Gradle module metadata, SHA-1 checks
- `clean`, `classes`, `compile*`, `process*Resources`, `test`, `jar`, `assemble`, `check`, `build`, `run`, `startScripts`,
  `distZip`, `distTar`, `installDist`
- JUnit Platform tests, `--tests`, `-x`, `-p`, `-q`, `--offline`, `--rerun-tasks`, `--continue`, `--args`
- annotation processors, toolchains among the JDKs already installed

### Builds bloodle cannot read

Loops, functions, custom tasks, `buildSrc`, included builds and in-house plugins are not interpreted. Instead, the first
build runs in Gradle, which also writes down the tasks it set up: sources, classpaths, options, order. The next builds run
from that description without Gradle. It is redone when a build script, plugin source or environment variable it depends
on changes, and at least once a day.

- Compiling, resources, tests, JARs, boot JARs and KSP 2 (`kspKotlin`, `kspTestKotlin`) then run in bloodle.
- A task bloodle does not know (a custom task, a `Zip`, expanded resources) runs in Gradle on its own, and only when its
  declared inputs or outputs changed. It goes straight to the project's Gradle daemon, over a connection kept open, while
  bloodle carries on with the rest. What it prints appears when it ends.
- What Gradle compiled in that first build is taken over, unless a source changed while Gradle was running. The first edit
  of each module afterwards still compiles that module in full.

Always Gradle, whole build: kapt, KSP 1, Android modules, Kotlin Multiplatform, Java above 21, and tasks that fail when run apart. In
an Android project, plain Kotlin or Java modules still benefit when built by themselves (`:domain:test`).

## Spring Boot

Most of the time of a small Spring edit is a new JVM loading Spring, whatever the build tool. So after a build, bloodle
starts the next test JVM ahead of time and loads the library classes the last run used. No project class is loaded and no
static initializer runs. It is thrown away if the classpath, arguments or environment differ. It holds 64 to 130 MB per
module, for at most 4 modules; an edit made within a second or two of the last build gains nothing. `bootRun` uses a JVM
class archive written in the background after the first start.

## Known differences

- Start scripts are shorter than Gradle's. No HTML test report is written, only the XML files.
- After a failed test, modules already running finish. Gradle would skip some of them.
- Classpaths hold the same jars as Gradle's, but not always in the same order: version conflicts and dependencies between
  modules can change it.
- `--stop` stops bloodle's workers, not Gradle's daemons.
- Only macOS has been tested. Blood itself is a pre-alpha language.

## Extra options

`--no-fallback` · `--classpaths` prints each module's resolved jars.

State lives in `<module>/build/bloodle` and in `~/.bloodle` (`BLOODLE_HOME`). The worker exits after 30 idle minutes.

## Checks

Each one compares with a real Gradle and takes a scratch directory: `checks/scenarios.py DIR 1|2`, `checks/resolution.py DIR`,
`checks/spring.py DIR`, `checks/spring_edits.py DIR`, `checks/refusals.py DIR`, `checks/bench.py DIR`. After `spring.py`:
`checks/imported.py DIR` (`buildSrc`, loops, custom tasks), `checks/processors.py DIR` (KSP, kapt, in-house plugin),
`checks/android.py DIR`. `checks/adoption.py DIR` edits sources while Gradle is running. `checks/isolation.py DIR` checks that the JVM started ahead of time cannot be noticed.
