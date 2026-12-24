# bloodle

A build tool that takes Gradle's command line and build files. The engine is written in
[Blood](https://github.com/anomalyco/blood); a small JVM worker stays warm to run javac, the Kotlin compiler and tests.

    ./build.sh      # needs Blood 0.0.22 and JAVA_HOME on a JDK 17+
    ./install.sh    # links ~/.local/bin/bloodle
    bloodle build

## Timings

Medians against a warm Gradle daemon, on an Apple M1 Pro with JDK 21. Small test projects: yours will differ.

| | Gradle | bloodle |
|---|---|---|
| Nothing to do | 0.6 s | 0.02 s |
| One Kotlin line, classes | 0.9 s | 0.2 s |
| One Kotlin line, build and tests | 2.6 s | 0.7 s |
| One Java line, classes | 0.8 s | 0.1 s |
| Spring Boot 3.4, one line, one `@SpringBootTest` context | 6.5 s | 1.7 s |
| Spring Boot 3.4, one line, 8 different contexts | 22.5 s | 3.2 s |
| Spring Boot 4.2, one line, one context | 7.6 s | 1.8 s |
| Spring Boot 4.2, one line, 8 different contexts | 23.3 s | 3.6 s |
| `clean build`, same sources (300 Kotlin files) | 8.0 s | 0.7 s |
| the same, everything recompiled, warm | 8.2-9.0 s | 6.0-7.6 s |
| the same, everything recompiled, nothing running yet | 29 s | 18 s |

The Spring tests start a web server, JPA and H2. With 8 contexts, tests run again at once first wait for the previous test
JVM to close down: 16.5 s instead of 3.2 s. bloodle does not speed up what the tests themselves wait for, such as
containers or remote calls.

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

Always Gradle, whole build: kapt, KSP 1, Android modules, Kotlin Multiplatform, Java above 21, and tasks that fail when run
apart. In an Android project, plain Kotlin or Java modules still benefit when built by themselves (`:domain:test`).

## Spring Boot

Most of the time of a small Spring edit is a new JVM loading Spring, whatever the build tool. So after a build, bloodle
starts the next test JVM ahead of time and loads the library classes the last run used. No project class is loaded and no
static initializer runs. It is thrown away if the classpath, arguments or environment differ. It holds 64 to 130 MB per
module, for at most 4 modules; an edit made within a second or two of the last build gains nothing. `bootRun` uses a JVM
class archive written in the background after the first start.

bloodle also returns as soon as the last test is done. The test JVM then runs its exit hooks on its own: since Spring
Boot 3.4 (4 included) each web server started by a test takes about 2 s to stop, one after the other. The next tests,
`clean`, `bootRun` or Gradle started by bloodle wait for it to end, for up to 30 s. A JVM with an agent (coverage) is waited for.

Modules are tested one at a time unless `org.gradle.parallel` or `--parallel` says otherwise, as in Gradle.

## Clean builds

`clean build` brings a module's compiled classes back when its sources, options and classpath are the ones of its last
*full* compile (`FROM-CACHE`). Results of incremental compiles are never brought back, so `clean` still starts afresh after
edits; `--rerun-tasks` always recompiles. Tests always run again. The first compile of a session is slow, as the Kotlin
compiler has to warm up; the worker then stays for 3 hours.

## Known differences

- Start scripts are shorter than Gradle's. No HTML test report is written, only the XML files,
  without what the tests printed.
- After a failed test, modules already running finish. Gradle would skip some of them.
- Classpaths hold the same jars as Gradle's, but not always in the same order: version conflicts and dependencies between
  modules can change it.
- A `./gradlew` started by hand right after bloodle does not wait for test JVMs that are still closing down.
- `--stop` stops bloodle's workers, not Gradle's daemons.
- Only macOS has been tested. Blood itself is a pre-alpha language.

## Extra options

`--no-fallback` · `--classpaths` prints each module's resolved jars.

State lives in `<module>/build/bloodle` and in `~/.bloodle` (`BLOODLE_HOME`). The worker exits after 3 idle hours.

## Checks

Each script compares with a real Gradle, unless noted, and takes a scratch directory.

| Script | What it covers |
|---|---|
| `checks/scenarios.py DIR 1` and `2` | edits in a multi-module Kotlin and Java project |
| `checks/resolution.py DIR` | dependency resolution |
| `checks/refusals.py DIR` | builds that must be handed to Gradle |
| `checks/spring.py DIR` | Spring Boot 3 and 4 outputs; run it before the scripts marked * |
| `checks/spring_edits.py DIR` * | edits in a Spring project, then `bootRun` |
| `checks/imported.py DIR` * | `buildSrc`, loops, custom tasks |
| `checks/processors.py DIR` * | KSP, kapt, an in-house plugin |
| `checks/android.py DIR` * | an Android app beside a plain module; needs `ANDROID_HOME` |
| `checks/adoption.py DIR` * | sources edited while Gradle is running |
| `checks/clean.py DIR` * | `clean` in every order |
| `checks/closing.py DIR` | test JVMs that close down late (bloodle alone) |
| `checks/isolation.py DIR` | the JVM started ahead of time cannot be noticed (bloodle alone) |
| `checks/bench.py DIR` | the timings without Spring |
